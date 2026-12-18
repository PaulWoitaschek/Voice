package voice.core.freebooks

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
private const val SHELF_FILE = "free_books.tsv"
private const val PAGE_SIZE = 100

// product: the smallest files first, as most listeners stream over mobile data
private val audioFormats = listOf("64Kbps MP3", "VBR MP3", "128Kbps MP3")

private val archiveJson = Json {
  ignoreUnknownKeys = true
  explicitNulls = false
  // format: sizes and lengths are text in most items and numbers in some
  isLenient = true
}

/**
 * product: The shelf comes with the app, as the catalog can't give one recording per book, the best
 * first. scripts/build_free_books_catalog.ts builds the file.
 */
@SingleIn(AppScope::class)
class FreeBookCatalog
internal constructor(
  okHttpClient: OkHttpClient,
  baseUrl: String,
  private val shelfFile: () -> InputStream,
) {

  @Inject
  constructor(
    okHttpClient: OkHttpClient,
    context: Context,
  ) : this(okHttpClient, ARCHIVE_URL, { context.assets.open(SHELF_FILE) })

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

  private val mutex = Mutex()

  // perf: the books of one language stay in memory, as most listeners keep to one language
  private var shelf: Pair<FreeBookLanguage, List<ShelfBook>>? = null

  suspend fun books(
    language: FreeBookLanguage,
    search: String = "",
    page: Int = 1,
    genre: FreeBookGenre? = null,
  ): FreeBookPage? = load {
    val words = search.searchWords()
    val found =
      shelf(language).filter { book ->
        (genre == null || genre.code in book.genres) &&
          // product: a word finds a book while the listener still types it
          words.all { word -> book.words.any { it.startsWith(word) } }
      }
    FreeBookPage(
      books = found.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE).map { it.book },
      hasMore = page * PAGE_SIZE < found.size,
    )
  }

  private suspend fun shelf(language: FreeBookLanguage): List<ShelfBook> = mutex.withLock {
    shelf?.takeIf { it.first == language }?.second
      ?: withContext(Dispatchers.IO) {
          shelfFile().bufferedReader().useLines { lines ->
            lines.mapNotNull { it.toShelfBook(language) }.toList()
          }
        }
        .also { shelf = language to it }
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

private class ShelfBook(
  val book: FreeBook,
  val genres: String,
  val words: List<String>,
)

// format: a line holds the language, the identifier, the title, the author, the codes of the
// genres, the stars and the number of reviews, with a tab between them
private fun String.toShelfBook(language: FreeBookLanguage): ShelfBook? {
  // perf: most lines are in another language, so the first field decides before the line is split
  if (!startsWith(language.code + "\t")) return null
  val fields = split('\t')
  if (fields.size < 7) return null
  val title = fields[2]
  val author = fields[3].takeIf { it.isNotEmpty() }
  val stars = fields[5].toDoubleOrNull()
  val reviews = fields[6].toIntOrNull()
  return ShelfBook(
    book =
      FreeBook(
        identifier = fields[1],
        title = title,
        author = author,
        rating = if (stars != null && reviews != null) FreeBookRating(stars, reviews) else null,
      ),
    genres = fields[4],
    words = "$title ${author.orEmpty()}".searchWords(),
  )
}

private val noLetterOrDigit = Regex("""[^\p{L}\p{N}]+""")
private val accent = Regex("""\p{M}+""")

// product: a search without accents finds a title with accents
internal fun String.searchWords(): List<String> =
  Normalizer.normalize(lowercase(), Normalizer.Form.NFD)
    .replace(accent, "")
    .split(noLetterOrDigit)
    .filter { it.isNotEmpty() }

private val version = Regex("""\s*\((?:version|ver\.?)\s*\d+\)""", RegexOption.IGNORE_CASE)

// product: a book shows one recording, so the number of the recording says nothing
internal fun String.withoutVersion(): String = replace(version, "").trim()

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

// format: each description is HTML. It starts with a line that repeats the title and ends with
// the same lines about LibriVox.
internal fun List<String>.toDescription(): String? {
  val text =
    joinToString("\n")
      .replace(lineBreak, "\n")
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
    .takeWhile { !it.startsWith("For further information", ignoreCase = true) }
    .filterNot { it.startsWith("LibriVox recording", ignoreCase = true) }
    .joinToString("\n\n")
    .takeIf { it.isNotEmpty() }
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
        title = title.withoutVersion(),
        author = metadata.creator.author(),
      ),
    chapters = chapters,
    description = metadata.description.toDescription(),
  )
}

// format: seconds like "3906.74", or a clock like "1:05:06" and "65:06"
internal fun parseLength(length: String): Duration? {
  val parts = length.split(':').map { it.toDoubleOrNull() ?: return null }
  val seconds = parts.fold(0.0) { sum, part -> sum * 60 + part }
  // guard: "NaN" and "Infinity" are numbers that are no duration
  return seconds.takeIf { it.isFinite() && it >= 0 }?.seconds
}
