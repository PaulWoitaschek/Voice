package voice.core.freebooks

import java.text.Normalizer
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

internal class ListedSeries(
  val language: String,
  val book: FreeBook,
  val words: List<String>,
)

private val catalogJson = Json { ignoreUnknownKeys = true }

@Serializable private class Catalog(val series: List<Entry>)

@Serializable
private class Entry(
  val language: String,
  val id: String,
  val feedUrl: String,
  val title: String,
  val author: String? = null,
  val coverUrl: String,
  val recommendation: JsonElement? = null,
)

@Serializable
private class Recommendation(
  val section: String,
  val position: Int,
  val durationMinutes: Int,
  val episodes: Int,
  val genre: String,
  val pitch: String,
)

internal fun parseSeriesCatalog(json: String): List<ListedSeries>? {
  val entries =
    try {
      catalogJson.decodeFromString<Catalog>(json).series
    } catch (_: IllegalArgumentException) {
      return null
    }
  if (entries.isEmpty()) return null
  val ids = mutableSetOf<String>()
  val feeds = mutableSetOf<String>()
  return entries.map { entry ->
    if (entry.language.isBlank() || entry.title.isBlank()) return null
    if (entry.id.isBlank() || '/' in entry.id || !ids.add(entry.id)) return null
    val feed = entry.feedUrl.rssFeedUrl() ?: return null
    if (!feeds.add(feed)) return null
    val book =
      FreeBook(
        identifier = entry.id,
        title = entry.title,
        author = entry.author?.takeIf { it.isNotBlank() },
        feedUrl = feed,
        coverUrl = entry.coverUrl.rssFeedUrl() ?: return null,
        pick = entry.recommendation?.toSeriesPick(),
      )
    ListedSeries(entry.language, book, "${book.title} ${book.author.orEmpty()}".searchWords())
  }
}

private fun JsonElement.toSeriesPick(): SeriesPick? {
  val pick =
    try {
      catalogJson.decodeFromJsonElement<Recommendation>(this)
    } catch (_: IllegalArgumentException) {
      return null
    }
  val section =
    when (pick.section) {
      "tonight" -> SeriesSection.Tonight
      "nonfiction" -> SeriesSection.Nonfiction
      "longListens" -> SeriesSection.LongListens
      else -> return null
    }
  if (pick.position !in 1..3 || pick.durationMinutes <= 0 || pick.episodes <= 0) return null
  val duration = pick.durationMinutes.minutes
  if (section == SeriesSection.Tonight && duration >= 3.hours) return null
  if (section == SeriesSection.LongListens && duration < 6.hours) return null
  if (pick.genre.isBlank() || pick.pitch.isBlank()) return null
  return SeriesPick(section, pick.position, duration, pick.episodes, pick.genre, pick.pitch)
}

private val noLetterOrDigit = Regex("""[^\p{L}\p{N}]+""")
private val accent = Regex("""\p{M}+""")

internal fun String.searchWords(): List<String> =
  Normalizer.normalize(lowercase(), Normalizer.Form.NFD)
    .replace(accent, "")
    .split(noLetterOrDigit)
    .filter { it.isNotEmpty() }
