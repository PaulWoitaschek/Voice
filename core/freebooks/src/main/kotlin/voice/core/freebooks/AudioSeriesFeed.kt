package voice.core.freebooks

import android.util.Xml
import java.io.InputStream
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.xmlpull.v1.XmlPullParser
import voice.core.data.ChapterId
import voice.core.data.fitIntoOneBook

internal class AudioSeriesFeed(
  val episodes: List<FreeBookChapter>,
  val description: String?,
  val explicit: Boolean,
)

private class Episode {
  var guid: String? = null
  var title: String? = null
  var url: String? = null
  var size: Long? = null
  var published: Long? = null
  var duration: Duration? = null
  var season: Int? = null
  var number: Int? = null
  var type: String? = null
}

private const val ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"
private const val CHANNEL_DEPTH = 3
private const val EPISODE_DEPTH = 4
private val explicitValues = setOf("yes", "true", "explicit")
// format: some publishers mark trailers and bonus episodes only in the title
private val extra = Regex("""(?i)\b(trailer|bonus|teaser)\b""")
private val noEpisodes = setOf("trailer", "bonus")

internal fun parseAudioSeriesFeed(input: InputStream): AudioSeriesFeed? {
  val parser = Xml.newPullParser()
  parser.setInput(input, null)
  val found = mutableListOf<Episode>()
  var episode: Episode? = null
  var description: String? = null
  var explicit = false
  while (parser.next() != XmlPullParser.END_DOCUMENT) {
    val current = episode
    when (parser.eventType) {
      XmlPullParser.START_TAG ->
        when {
          parser.depth == CHANNEL_DEPTH && parser.tag() == "item" -> episode = Episode()
          parser.depth == CHANNEL_DEPTH ->
            when (parser.tag()) {
              "description" -> description = parser.nextText()
              "itunes:explicit" ->
                explicit = parser.nextText().trim().lowercase() in explicitValues || explicit
            }
          parser.depth == EPISODE_DEPTH && current != null ->
            when (parser.tag()) {
              "guid" -> current.guid = parser.nextText().trim().takeIf { it.isNotEmpty() }
              "title" -> current.title = parser.nextText().trim()
              "enclosure" -> {
                current.url =
                  parser.getAttributeValue(null, "url")?.takeIf {
                    it.toHttpUrlOrNull()?.isHttps == true
                  }
                current.size = parser.getAttributeValue(null, "length")?.toLongOrNull()
              }
              "itunes:explicit" ->
                explicit = parser.nextText().trim().lowercase() in explicitValues || explicit
              "pubDate" -> current.published = parsePublished(parser.nextText())
              "itunes:duration" -> current.duration = parseLength(parser.nextText().trim())
              "itunes:season" -> current.season = parser.nextText().trim().toIntOrNull()
              "itunes:episode" -> current.number = parser.nextText().trim().toIntOrNull()
              "itunes:episodeType" -> current.type = parser.nextText().trim().lowercase()
            }
        }
      XmlPullParser.END_TAG ->
        if (parser.depth == CHANNEL_DEPTH && parser.tag() == "item" && current != null) {
          found += current
          episode = null
        }
    }
  }
  val episodes =
    found
      .filter {
        it.url != null && it.type !in noEpisodes && !extra.containsMatchIn(it.title.orEmpty())
      }
      .distinctBy { it.url }
      .inOrder()
      .map { episode ->
        FreeBookChapter(
          url = episode.url!!,
          guid = episode.guid,
          name = episode.title.orEmpty(),
          duration = episode.duration ?: Duration.ZERO,
          size = episode.size ?: 0L,
        )
      }
  if (episodes.isEmpty() || !episodes.map { ChapterId(it.url) }.fitIntoOneBook()) return null
  return AudioSeriesFeed(
    episodes = episodes,
    description = description?.toDescription(),
    explicit = explicit,
  )
}

// format: feeds also have a title and a duration from other namespaces
private fun XmlPullParser.tag(): String? =
  when {
    namespace.isNullOrEmpty() -> name
    namespace.equals(ITUNES, ignoreCase = true) -> "itunes:$name"
    else -> null
  }

private fun List<Episode>.inOrder(): List<Episode> {
  // format: many feeds number only some episodes or give a number twice, their dates are right
  val numbered = all { it.number != null } && distinctBy { it.season to it.number }.size == size
  return when {
    numbered && all { it.season != null } ->
      sortedWith(compareBy({ it.season ?: 0 }, { it.number }))
    all { it.published != null } -> sortedWith(compareBy({ it.published }, { it.number }))
    numbered -> sortedBy { it.number }
    // format: a feed lists its newest episode first
    else -> asReversed()
  }
}

// format: "Tue, 15 Dec 2026 05:00:00 GMT", also with "-0000", and without the day of the week
private fun parsePublished(text: String): Long? {
  val date = text.trim().substringAfter(", ")
  return try {
    SimpleDateFormat("d MMM yyyy HH:mm:ss z", Locale.US).parse(date)?.time
  } catch (_: ParseException) {
    null
  }
}

// format: seconds like "3906.74", or a clock like "1:05:06" and "65:06"
private fun parseLength(length: String): Duration? {
  val parts = length.split(':').map { it.toDoubleOrNull() ?: return null }
  val seconds = parts.fold(0.0) { sum, part -> sum * 60 + part }
  // guard: "NaN" and "Infinity" are numbers that are no duration
  return seconds.takeIf { it.isFinite() && it >= 0 }?.seconds
}

private val lineBreak = Regex("""<br\s*/?>|</?p[^>]*>|</?div[^>]*>""", RegexOption.IGNORE_CASE)
private val tag = Regex("""<[^>]*>""")
private val numericEntity = Regex("""&#(x?)([0-9a-fA-F]+);""")
private val entities =
  mapOf(
    "&amp;" to "&",
    "&quot;" to "\"",
    "&apos;" to "'",
    "&nbsp;" to " ",
    "&lt;" to "<",
    "&gt;" to ">",
  )

private fun String.toDescription(): String? {
  val text =
    replace(lineBreak, "\n")
      .replace(tag, "")
      .replace(numericEntity) { match ->
        val (hex, digits) = match.destructured
        digits.toIntOrNull(if (hex.isEmpty()) 10 else 16)?.let { String(Character.toChars(it)) }
          ?: ""
      }
      .let { entities.entries.fold(it) { text, (entity, char) -> text.replace(entity, char) } }
  return text
    .lines()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .joinToString("\n\n")
    .takeIf { it.isNotEmpty() }
}
