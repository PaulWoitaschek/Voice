package voice.core.freebooks

import kotlinx.serialization.Serializable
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
) {

  fun initialLayout(): RssLayout {
    val seasons = episodes.map { it.season }.toSet()
    return RssLayout(bySeason = null !in seasons && seasons.size > 1)
  }

  fun groups(layout: RssLayout): List<RssGroup> {
    if (!layout.bySeason) {
      return listOf(RssGroup(title, null, episodes, null in layout.split))
    }
    val seasons = episodes.groupBy { it.season }.toSortedMap(nullsLast())
    if (layout.joined) {
      return listOf(RssGroup(title, null, seasons.values.flatten(), false))
    }
    return seasons.map { (season, parts) ->
      val name = parts.map { it.name.replace(partNumber, "").trim() }.distinct().singleOrNull()
      RssGroup(name?.ifBlank { title } ?: title, season, parts, season in layout.split)
    }
  }
}

private val partNumber = Regex("""\s*\(\d+\s*/\s*\d+\).*""")

class RssGroup(
  val title: String,
  val season: Int?,
  val episodes: List<FreeBookChapter>,
  val split: Boolean,
) {
  fun episodeName(index: Int): String =
    episodes[index].name.ifBlank {
      val number = if (season == null) "${index + 1}" else "$season.${index + 1}"
      "$title · $number"
    }
}

@Serializable
data class RssLayout(
  val bySeason: Boolean,
  val split: Set<Int?> = emptySet(),
  val joined: Boolean = false,
) {
  fun toggle(season: Int?): RssLayout =
    copy(split = if (season in split) split - season else split + season)

  fun joinAll(): RssLayout = copy(joined = true)

  fun restore(): RssLayout = copy(joined = false)
}
