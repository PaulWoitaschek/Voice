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
// product: the recordings of one book lie far apart in the order by downloads, so one page has to
// hold most of them to show the best one. 500 entries are about 70 kB.
private const val PAGE_SIZE = 500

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
    genre: FreeBookGenre? = null,
  ): FreeBookPage? = load {
    val result =
      api.search(catalogQuery(language, search, genre), rows = PAGE_SIZE, page = page).response
    FreeBookPage(
      books = result.docs.mapNotNull { it.toFreeBook() }.oneRecordingPerBook(),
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
  genre: FreeBookGenre? = null,
): String {
  val languages = language.aliases.joinToString(" OR ")
  // guard: only letters and digits reach the query. In lower case, as AND, OR and NOT in upper
  // case are operators. A hyphen or a comma in a word makes the archive fail or find nothing.
  val words = search.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }
  // product: the star finds a word while the listener still types it
  val terms = words.joinToString("") { " AND (title:($it*) OR creator:($it*))" }
  val subjects =
    genre?.subjects?.joinToString(prefix = " AND subject:(", separator = " OR ", postfix = ")") {
      "\"$it\""
    } ?: ""
  // product: a collection is many short works by many readers, not a book
  return "collection:librivoxaudio AND mediatype:audio AND language:($languages)" +
    " AND NOT title:(collection OR sammlung)$subjects$terms"
}

private fun SearchDoc.toFreeBook(): FreeBook? {
  val title = title.firstOrNull() ?: return null
  return FreeBook(
    identifier = identifier,
    title = title.withoutVersion(),
    author = creator.author(),
    rating = // format: a review without stars counts as zero stars
    averageRating?.takeIf { it > 0 && reviews > 0 }?.let { FreeBookRating(it, reviews) },
  )
}

private val version = Regex("""\s*\((?:version|ver\.?)\s*\d+\)""", RegexOption.IGNORE_CASE)

// product: the shelf shows one recording of a book, so the number of the recording says nothing
internal fun String.withoutVersion(): String = replace(version, "").trim()

private val byAuthor = Regex(""",? by .*$""")
private val noLetterOrDigit = Regex("""[^\p{L}\p{N}]+""")

// format: the catalog doesn't link the recordings of one book. The title and the last name of the
// author are the same for most of them.
val FreeBook.work: String
  get() {
    val title =
      title
        .lowercase()
        .replace(Regex("""\(.*?\)"""), "")
        .replace(byAuthor, "")
        .replace(noLetterOrDigit, " ")
        .trim()
        .removePrefix("the ")
    val lastName =
      author?.substringBefore(',')?.lowercase()?.split(noLetterOrDigit)?.lastOrNull {
        it.isNotEmpty()
      }
    return "$title|${lastName.orEmpty()}"
  }

// product: few reviews say little, so each recording starts with five reviews of four stars
private val FreeBook.score: Double
  get() {
    val reviews = rating?.reviews ?: 0
    val stars = (rating?.average ?: 0.0) * reviews
    return (stars + 4.0 * 5) / (reviews + 5)
  }

/**
 * product: A book with several recordings shows the best rated one, at the place of the most
 * downloaded one.
 */
internal fun List<FreeBook>.oneRecordingPerBook(): List<FreeBook> {
  val best = groupBy { it.work }.mapValues { (_, recordings) -> recordings.maxBy { it.score } }
  return map { it.work }.distinct().map(best::getValue)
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
