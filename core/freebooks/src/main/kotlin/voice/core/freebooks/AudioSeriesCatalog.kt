package voice.core.freebooks

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParserException
import voice.core.logging.api.Logger

private const val LIST_FILE = "audio_series.tsv"

@SingleIn(AppScope::class)
class AudioSeriesCatalog
internal constructor(
  private val okHttpClient: OkHttpClient,
  private val listFile: () -> InputStream,
) {

  @Inject
  constructor(
    okHttpClient: OkHttpClient,
    context: Context,
  ) : this(okHttpClient, { context.assets.open(LIST_FILE) })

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

  internal suspend fun feed(url: String): AudioSeriesFeed? =
    withContext(Dispatchers.IO) {
      try {
        okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
          if (response.isSuccessful) {
            parseAudioSeriesFeed(response.body.byteStream())
          } else {
            Logger.w("A feed answered with HTTP ${response.code}")
            null
          }
        }
      } catch (e: IOException) {
        Logger.d("Could not reach a feed: ${e::class.simpleName}")
        null
      } catch (e: XmlPullParserException) {
        Logger.w("A feed is no RSS: ${e::class.simpleName}")
        null
      } catch (e: IllegalArgumentException) {
        Logger.w("A feed has no valid address: ${e::class.simpleName}")
        null
      }
    }
}

private class ListedSeries(
  val language: String,
  val book: FreeBook,
  val words: List<String>,
)

// format: TSV columns are language, id, feed, title, maker and cover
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
      ),
    words = "$title ${author.orEmpty()}".searchWords(),
  )
}

private val noLetterOrDigit = Regex("""[^\p{L}\p{N}]+""")
private val accent = Regex("""\p{M}+""")

// product: a search without accents finds a title with accents
private fun String.searchWords(): List<String> =
  Normalizer.normalize(lowercase(), Normalizer.Form.NFD)
    .replace(accent, "")
    .split(noLetterOrDigit)
    .filter { it.isNotEmpty() }
