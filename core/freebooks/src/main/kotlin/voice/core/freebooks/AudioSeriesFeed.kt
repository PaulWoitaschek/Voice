package voice.core.freebooks

import android.util.Xml
import java.io.InputStream
import java.text.ParseException
import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import voice.core.data.ChapterId
import voice.core.data.fitIntoOneBook

internal class AudioSeriesFeed(
  val title: String?,
  val author: String?,
  val coverUrl: String?,
  val episodes: List<FreeBookChapter>,
  val description: String?,
  val explicit: Boolean,
  val serial: Boolean,
)

private class Episode {
  var guid: String? = null
  var title: String? = null
  var url: String? = null
  var size: Long? = null
  var published: OffsetDateTime? = null
  var duration: Duration? = null
  var season: Int? = null
  var number: Int? = null
  var type: String? = null

  val isBonus: Boolean
    get() = type == "bonus" || bonus.containsMatchIn(title.orEmpty())
}

private const val ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"
private const val CHANNEL_DEPTH = 3
private const val EPISODE_DEPTH = 4
private val explicitValues = setOf("yes", "true", "explicit")
// format: some publishers mark trailers and bonus episodes only in the title
private val trailer = Regex("""(?i)\b(trailer|teaser)\b""")
private val bonus = Regex("""(?i)\bbonus\b""")

internal fun parseAudioSeriesFeed(input: InputStream, custom: Boolean): AudioSeriesFeed? =
  try {
    readFeed(input, custom)
  } catch (_: XmlPullParserException) {
    null
  } catch (e: RuntimeException) {
    // platform: Android throws RuntimeException for undeclared prefixes in XML attributes
    if (e is CancellationException) throw e
    null
  }

private fun readFeed(input: InputStream, custom: Boolean): AudioSeriesFeed? {
  val parser = Xml.newPullParser()
  parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
  parser.setInput(input, null)
  while (parser.nextToken() != XmlPullParser.START_TAG) {
    if (parser.eventType == XmlPullParser.DOCDECL || parser.eventType == XmlPullParser.END_DOCUMENT)
      return null
  }
  if (
    parser.tag() != "rss" ||
      parser.nextTag() != XmlPullParser.START_TAG ||
      parser.tag() != "channel"
  )
    return null
  val found = mutableListOf<Episode>()
  var episode: Episode? = null
  var title: String? = null
  var author: String? = null
  var artwork: String? = null
  var imageUrl: String? = null
  var image = false
  var description: String? = null
  var explicit = false
  var serial = false
  while (parser.next() != XmlPullParser.END_DOCUMENT) {
    val current = episode
    when (parser.eventType) {
      XmlPullParser.START_TAG ->
        when {
          parser.depth < CHANNEL_DEPTH -> return null
          parser.depth == CHANNEL_DEPTH && parser.tag() == "item" -> episode = Episode()
          parser.depth == CHANNEL_DEPTH ->
            when (parser.tag()) {
              "title" ->
                if (custom) title = parser.nextText().takeUnless { it.isBlank() }?.rssSeriesName()
              "itunes:author" -> if (custom) author = parser.nextText().rssLabel()
              "itunes:type" ->
                if (custom) serial = parser.nextText().trim().equals("serial", ignoreCase = true)
              "itunes:image" ->
                if (custom) artwork = parser.getAttributeValue(null, "href")?.rssFeedUrl()
              "image" -> image = custom
              "description" -> if (!custom) description = parser.nextText()
              "itunes:explicit" ->
                explicit = parser.nextText().trim().lowercase() in explicitValues || explicit
            }
          parser.depth == EPISODE_DEPTH && image && parser.tag() == "url" ->
            imageUrl = parser.nextText().rssFeedUrl()
          parser.depth == EPISODE_DEPTH && current != null ->
            when (parser.tag()) {
              "guid" -> current.guid = parser.nextText().trim().takeIf { it.isNotEmpty() }
              "title" ->
                current.title =
                  if (custom) parser.nextText().rssEpisodeName() else parser.nextText().trim()
              "enclosure" -> current.readEnclosure(parser, custom)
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
        if (parser.depth == CHANNEL_DEPTH) {
          if (current != null) found += current
          episode = null
          image = false
        }
    }
  }
  if (parser.depth != 0) return null
  val episodes =
    found
      .filter {
        val name = it.title.orEmpty()
        it.url != null &&
          it.type != "trailer" &&
          !trailer.containsMatchIn(name) &&
          (custom || !it.isBonus)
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
          season = episode.season?.takeIf { it > 0 },
          number = episode.number?.takeIf { custom && it > 0 },
          published = if (custom) episode.published?.toLocalDate()?.toString() else null,
          bonus = custom && episode.isBonus,
        )
      }
  if (!custom && !episodes.map { ChapterId(it.url) }.fitIntoOneBook()) return null
  return AudioSeriesFeed(
    title = title,
    author = author,
    coverUrl = artwork ?: imageUrl,
    episodes = episodes,
    description = description?.toDescription(),
    explicit = explicit,
    serial = serial,
  )
}

// guard: feed titles can contain transcripts or private URLs
internal fun String.rssLabel(): String? =
  trim().takeUnless { it.isEmpty() || "://" in it }?.take(512)

internal fun String.rssSeriesName(): String = rssLabel() ?: "RSS"

private val audioExtensions = setOf("mp3", "m4a", "m4b", "aac", "flac", "oga", "ogg", "opus", "wav")

private fun Episode.readEnclosure(parser: XmlPullParser, custom: Boolean) {
  val link = parser.getAttributeValue(null, "url") ?: return
  if (custom) {
    if (url != null) return
    val address = link.rssFeedUrl() ?: return
    val mime =
      parser.getAttributeValue(null, "type").orEmpty().substringBefore(';').trim().lowercase()
    val audio =
      when (mime) {
        "",
        "application/octet-stream" ->
          address.substringBefore('?').substringAfterLast('.').lowercase() in audioExtensions
        "application/ogg" -> true
        else -> mime.startsWith("audio/")
      }
    if (!audio) return
    url = address
  } else {
    url = link.takeIf { it.toHttpUrlOrNull()?.isHttps == true }
  }
  size = parser.getAttributeValue(null, "length")?.toLongOrNull()?.takeIf { it >= 0 }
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
    all { it.published != null } ->
      sortedWith(compareBy({ it.published?.toEpochSecond() }, { it.number }))
    numbered -> sortedBy { it.number }
    // format: a feed lists its newest episode first
    else -> asReversed()
  }
}

// format: "Tue, 15 Dec 2026 05:00:00 GMT", also with "-0000", and without the day of the week
private fun parsePublished(text: String): OffsetDateTime? {
  val date = text.trim().substringAfter(", ")
  return try {
    OffsetDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME)
  } catch (_: DateTimeParseException) {
    // compat: the catalog also accepts named time zones such as PST
    try {
      SimpleDateFormat("d MMM yyyy HH:mm:ss z", Locale.US)
        .parse(date)
        ?.toInstant()
        ?.atOffset(ZoneOffset.UTC)
    } catch (_: ParseException) {
      null
    }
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
