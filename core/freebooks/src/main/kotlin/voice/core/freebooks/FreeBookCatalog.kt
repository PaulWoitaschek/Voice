package voice.core.freebooks

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.create
import voice.core.data.ChapterId
import voice.core.data.fitIntoOneBook
import voice.core.logging.api.Logger

private const val ARCHIVE_URL = "https://archive.org/"
private const val PAGE_SIZE = 50

// product: the smallest files first, as most listeners stream over mobile data
private val audioFormats = listOf("64Kbps MP3", "VBR MP3", "128Kbps MP3")

private val archiveJson = Json {
  ignoreUnknownKeys = true
  explicitNulls = false
  // format: sizes and lengths are text in most items and numbers in some
  isLenient = true
}

@SingleIn(AppScope::class)
class FreeBookCatalog
internal constructor(
  okHttpClient: OkHttpClient,
  baseUrl: String,
) {

  @Inject constructor(okHttpClient: OkHttpClient) : this(okHttpClient, ARCHIVE_URL)

  // perf: built on the first use, so Voice doesn't set it up for listeners who never open the
  // catalog
  private val api: ArchiveApi by lazy {
    Retrofit.Builder()
      .baseUrl(baseUrl)
      .client(
        okHttpClient
          .newBuilder()
          .connectTimeout(10, TimeUnit.SECONDS)
          .readTimeout(30, TimeUnit.SECONDS)
          .build(),
      )
      .addConverterFactory(archiveJson.asConverterFactory("application/json".toMediaType()))
      .build()
      .create()
  }

  suspend fun books(
    language: FreeBookLanguage,
    search: String = "",
    page: Int = 1,
  ): FreeBookPage? = load {
    val result = api.search(catalogQuery(language, search), rows = PAGE_SIZE, page = page).response
    FreeBookPage(
      books = result.docs.mapNotNull { it.toFreeBook() },
      hasMore = page * PAGE_SIZE < result.numFound,
    )
  }

  suspend fun detail(identifier: String): FreeBookDetail? = load {
    api.metadata(identifier).toDetail()
  }

  private suspend fun <T> load(request: suspend () -> T): T? =
    try {
      request()
    } catch (e: IOException) {
      Logger.d("Could not reach the catalog: ${e::class.simpleName}")
      null
    } catch (e: HttpException) {
      Logger.w("The catalog answered with HTTP ${e.code()}")
      null
    } catch (e: SerializationException) {
      Logger.w("The catalog answered in an unexpected way: ${e::class.simpleName}")
      null
    }
}

internal fun catalogQuery(
  language: FreeBookLanguage,
  search: String,
): String {
  val languages = language.aliases.joinToString(" OR ")
  // guard: only letters and digits reach the query. In lower case, as AND, OR and NOT in upper
  // case are operators. A hyphen or a comma in a word makes the archive fail or find nothing.
  val words = search.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }
  // product: the star finds a word while the listener still types it
  val terms = words.joinToString("") { " AND (title:($it*) OR creator:($it*))" }
  return "collection:librivoxaudio AND mediatype:audio AND language:($languages)$terms"
}

private fun SearchDoc.toFreeBook(): FreeBook? {
  val title = title.firstOrNull() ?: return null
  return FreeBook(identifier = identifier, title = title, author = creator.author())
}

private fun List<String>.author(): String? = joinToString().takeIf { it.isNotEmpty() }

internal fun MetadataResponse.toDetail(): FreeBookDetail? {
  val metadata = metadata ?: return null
  val title = metadata.title.firstOrNull() ?: return null
  val format =
    audioFormats.firstOrNull { format -> files.any { it.format == format } } ?: return null
  val chapters =
    files
      .filter { it.format == format }
      // format: the names give the order, the track numbers of many books are wrong
      .sortedBy { it.name }
      .map { file ->
        FreeBookChapter(
          url =
            "${ARCHIVE_URL}download"
              .toHttpUrl()
              .newBuilder()
              .addPathSegment(metadata.identifier)
              .addPathSegments(file.name)
              .build()
              .toString(),
          name = file.title ?: file.name,
          duration = file.length?.let(::parseLength) ?: Duration.ZERO,
          size = file.size?.toLongOrNull() ?: 0L,
        )
      }
  if (chapters.isEmpty() || !chapters.map { ChapterId(it.url) }.fitIntoOneBook()) return null
  return FreeBookDetail(
    book =
      FreeBook(
        identifier = metadata.identifier,
        title = title,
        author = metadata.creator.author(),
      ),
    chapters = chapters,
  )
}

// format: seconds like "3906.74", or a clock like "1:05:06" and "65:06"
internal fun parseLength(length: String): Duration? {
  val parts = length.split(':').map { it.toDoubleOrNull() ?: return null }
  val seconds = parts.fold(0.0) { sum, part -> sum * 60 + part }
  // guard: "NaN" and "Infinity" are numbers that are no duration
  return seconds.takeIf { it.isFinite() && it >= 0 }?.seconds
}
