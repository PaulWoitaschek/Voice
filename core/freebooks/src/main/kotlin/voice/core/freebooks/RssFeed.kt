package voice.core.freebooks

import voice.core.data.BookId

sealed interface RssPreview {
  class Ready(val feed: RssFeed) : RssPreview

  class Existing(val id: BookId) : RssPreview

  data object InvalidLink : RssPreview

  data object NoEpisodes : RssPreview

  data object Unavailable : RssPreview
}

class RssFeed(
  val url: String,
  val title: String,
  val author: String?,
  val coverUrl: String?,
  val episodes: List<FreeBookChapter>,
  val serial: Boolean,
)

data class RssStory(
  val title: String,
  val episodes: List<FreeBookChapter>,
  val series: String? = null,
  val season: Int? = null,
)

fun RssFeed.stories(owned: Set<String>): List<RssStory> {
  val novel = serial && episodes.none { it.season != null || seasonNumber.containsMatchIn(it.name) }
  val chapters = episodes.map { part(it, novel) }
  val counts = chapters.groupingBy { it.group }.eachCount()
  return chapters
    .groupBy {
      val group = it.group
      if (group?.total != null && counts[group] == 1)
        group.withoutSubtitle().takeUnless { it in counts } ?: group
      else group
    }
    .flatMap { (group, parts) ->
      val duplicates =
        if (group?.season == null) emptySet()
        else
          parts
            .mapNotNull { it.position }
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
      val (ambiguous, unique) =
        parts.partition { it.position in duplicates && it.episode.url !in owned }
      val story = group?.takeIf { unique.isNotEmpty() }?.story(unique, novel)
      val separate = if (story == null) parts else ambiguous
      listOfNotNull(story) +
        separate.map { RssStory(it.episode.name.ifBlank { title }, listOf(it.episode)) }
    }
    .sortedWith(
      compareBy<RssStory> { it.season ?: Int.MAX_VALUE }
        .thenByDescending { it.episodes.last().published },
    )
}

private data class Group(val title: String, val season: Int? = null, val total: Int? = null)

private fun Group.withoutSubtitle(): Group {
  // format: a period can start a subtitle or end an abbreviation such as "Dr."
  val prefix = title.substringBefore(". ")
  return if (' ' in prefix) copy(title = prefix) else this
}

private class Part(
  val episode: FreeBookChapter,
  val group: Group? = null,
  val number: Int? = episode.number,
  val title: String? = null,
) {
  // format: episode numbers span a season, but part numbers restart for each story
  val storyTitle = title.takeIf { episode.number == null }
  val position = number?.let { storyTitle to it }
}

private val seasonNumber = Regex("""\(S(\d{1,5})/?[FE](\d{1,5})\)""", RegexOption.IGNORE_CASE)
private val partNumber = Regex("""\((\d{1,5})\s*/\s*(\d{1,5})\)""")

internal fun String.rssEpisodeName(): String {
  rssLabel()?.let {
    return it
  }
  val prefix = substringBefore("://").take(512)
  val number = seasonNumber.find(prefix) ?: partNumber.find(prefix) ?: return ""
  return prefix.take(number.range.last + 1).trim()
}

private fun RssFeed.part(episode: FreeBookChapter, novel: Boolean): Part {
  if (episode.bonus) return Part(episode)
  val name = episode.name
  val part = partNumber.find(name)
  val prefix = part?.let { name.substringBefore(it.value).trim().ifBlank { null } }
  val number = part?.groupValues?.get(1)?.toInt()
  if (episode.season != null) {
    return Part(episode, Group(title, episode.season), episode.number ?: number, prefix)
  }
  val season = seasonNumber.find(name)
  if (season != null) {
    val series = name.substringBefore(season.value).trim()
    val (index, position) = season.destructured
    if (series.isNotEmpty() && index.toInt() > 0 && position.toInt() > 0) {
      return Part(episode, Group(series, index.toInt()), position.toInt())
    }
  }
  if (part != null && prefix != null) {
    val group = Group(prefix, total = part.groupValues[2].toInt())
    return Part(episode, group, number, prefix)
  }
  return Part(episode, if (novel) Group(title) else null)
}

private fun Group.story(parts: List<Part>, novel: Boolean): RssStory? {
  val numbers = parts.mapNotNull { it.number }
  if (season == null && numbers.distinct().size != numbers.size) return null
  if (total != null && (!novel && parts.size != total || numbers.any { it !in 1..total }))
    return null
  val numbered =
    numbers.size == parts.size &&
      (season == null || parts.all { it.storyTitle == parts.first().storyTitle })
  val ordered = if (numbered) parts.sortedBy { it.number } else parts
  val name = parts.map { it.title }.distinct().singleOrNull() ?: title
  return RssStory(
    title = name,
    episodes = ordered.map { it.episode },
    series = title.takeIf { season != null },
    season = season,
  )
}
