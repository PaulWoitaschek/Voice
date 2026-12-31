package voice.core.freebooks

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import voice.core.logging.api.Logger

private const val LIST_FILE = "audio_series.tsv"

@SingleIn(AppScope::class)
class AudioSeriesCatalog
internal constructor(
  okHttpClient: OkHttpClient,
  private val listFile: () -> InputStream,
) {

  @Inject
  constructor(
    okHttpClient: OkHttpClient,
    context: Context,
  ) : this(okHttpClient, { context.assets.open(LIST_FILE) })

  internal val client = okHttpClient.newBuilder().followSslRedirects(false).build()
  private var list: List<ListedSeries>? = null

  suspend fun series(
    language: FreeBookLanguage,
    search: String = "",
  ): List<FreeBook>? {
    val all = list() ?: return null
    val words = search.searchWords()
    return all
      .filter { it.language == language.code }
      .filter { series -> words.all { word -> series.words.any { it.startsWith(word) } } }
      .map { it.book }
  }

  internal suspend fun find(identifier: String): FreeBook? =
    list()?.find { it.book.identifier == identifier }?.book

  private suspend fun list(): List<ListedSeries>? =
    list
      ?: try {
        withContext(Dispatchers.IO) {
            listFile().bufferedReader().useLines { lines ->
              lines.mapNotNull { it.toListedSeries() }.toList()
            }
          }
          .also { list = it }
      } catch (e: IOException) {
        Logger.w("Could not read the series: ${e::class.simpleName}")
        null
      }

  suspend fun detail(book: FreeBook): FreeBookDetail? {
    val feed = feed(book.feedUrl) ?: return null
    return FreeBookDetail(
      book = book,
      chapters = feed.episodes,
      description = feed.description,
      explicit = feed.explicit,
    )
  }

  suspend fun preview(url: String): RssPreview {
    val address = url.rssFeedUrl() ?: return RssPreview.InvalidLink
    return fetch(address) { input ->
      val feed = parseAudioSeriesFeed(input, custom = true)
      when {
        feed == null -> RssPreview.InvalidLink
        feed.episodes.isEmpty() -> RssPreview.NoEpisodes
        feed.title == null -> RssPreview.InvalidLink
        else ->
          RssPreview.Ready(
            RssFeed(address, feed.title, feed.author, feed.coverUrl, feed.episodes, feed.serial),
          )
      }
    } ?: RssPreview.Unavailable
  }

  internal suspend fun feed(url: String): AudioSeriesFeed? =
    fetch(url) { input ->
      parseAudioSeriesFeed(input, custom = false)?.takeIf { it.episodes.isNotEmpty() }
    }

  private suspend fun <T> fetch(url: String, read: (InputStream) -> T): T? =
    withContext(Dispatchers.IO) {
      try {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
          if (response.isSuccessful) {
            read(response.body.byteStream())
          } else {
            Logger.w("A feed answered with HTTP ${response.code}")
            null
          }
        }
      } catch (e: IOException) {
        Logger.d("Could not reach a feed: ${e::class.simpleName}")
        null
      } catch (e: IllegalArgumentException) {
        Logger.w("A feed has no valid address: ${e::class.simpleName}")
        null
      }
    }
}

internal fun String.rssFeedUrl(): String? {
  val input = trim()
  val prefix = "https://"
  if (!input.startsWith(prefix, ignoreCase = true) || input.getOrNull(prefix.length) == '/')
    return null
  if (input.any { it == '\\' || it.isISOControl() }) return null
  val url = input.toHttpUrlOrNull() ?: return null
  if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
  return url.newBuilder().fragment(null).build().toString()
}

private class ListedSeries(
  val language: String,
  val book: FreeBook,
  val words: List<String>,
)

// format: language, id, feed, title, maker, cover, then optional pick fields
private fun String.toListedSeries(): ListedSeries? {
  val fields = split('\t')
  if (fields.size < 6) return null
  val title = fields[3]
  val author = fields[4].takeIf { it.isNotEmpty() }
  return ListedSeries(
    language = fields[0],
    book =
      FreeBook(
        identifier = fields[1],
        title = title,
        author = author,
        feedUrl = fields[2],
        coverUrl = fields[5],
        pick = seriesPick(fields),
      ),
    words = "$title ${author.orEmpty()}".searchWords(),
  )
}

private fun seriesPick(fields: List<String>): SeriesPick? {
  if (fields.size != 12) return null
  val section = SeriesSection.entries.find { it.name == fields[6] } ?: return null
  val position = fields[7].toIntOrNull() ?: return null
  val duration = fields[8].toIntOrNull()?.minutes ?: return null
  val episodes = fields[9].toIntOrNull() ?: return null
  if (position !in 1..3 || duration <= Duration.ZERO || episodes <= 0) return null
  if (section == SeriesSection.Tonight && duration >= 3.hours) return null
  if (section == SeriesSection.LongListens && duration < 6.hours) return null
  val genre = fields[10].takeIf { it.isNotBlank() } ?: return null
  val pitch = fields[11].takeIf { it.isNotBlank() } ?: return null
  return SeriesPick(section, position, duration, episodes, genre, pitch)
}

private val noLetterOrDigit = Regex("""[^\p{L}\p{N}]+""")
private val accent = Regex("""\p{M}+""")

private fun String.searchWords(): List<String> =
  Normalizer.normalize(lowercase(), Normalizer.Form.NFD)
    .replace(accent, "")
    .split(noLetterOrDigit)
    .filter { it.isNotEmpty() }
