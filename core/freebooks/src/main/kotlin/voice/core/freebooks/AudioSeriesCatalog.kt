package voice.core.freebooks

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import voice.core.logging.api.Logger

@SingleIn(AppScope::class)
class AudioSeriesCatalog
internal constructor(
  okHttpClient: OkHttpClient,
  cacheDir: File,
  clock: Clock,
  listFile: () -> InputStream,
) {

  @Inject
  constructor(
    okHttpClient: OkHttpClient,
    context: Context,
    clock: Clock,
  ) : this(okHttpClient, context.noBackupFilesDir, clock, { context.assets.open("series.json") })

  internal val client = okHttpClient.newBuilder().followSslRedirects(false).build()
  private val cache = SeriesCatalogCache(cacheDir, clock, listFile)

  private val changes = MutableStateFlow(0)
  val revision = changes.asStateFlow()

  suspend fun refresh() =
    withContext(Dispatchers.IO) {
      if (cache.refresh(client)) changes.update { it + 1 }
    }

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

  private suspend fun list(): List<ListedSeries>? = withContext(Dispatchers.IO) { cache.list() }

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
