package voice.core.freebooks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before

class FreeBookCatalogTest {

  private val server = MockWebServer()
  private lateinit var catalog: FreeBookCatalog
  private var shelf =
    """
    en\tadventures_holmes\tAdventures of Sherlock Holmes\tSir Arthur Conan Doyle\tam\t4.8\t13
    de\tfaust_1\tFaust\tJohann Wolfgang von Goethe\t\t\t
    en\temma_librivox\tEmma\tJane Austen\tru\t5.0\t6
    en\ttime_machine\tTime Machine\tH. G. Wells\tas\t\t
    de\tmisere\tDie Misère\tÉmile Zola\t\t\t
    en\tbeowulf\tBeowulf\t\t\t\t
    """
      .trimIndent()
      .replace("\\t", "\t")

  @Before
  fun setUp() {
    server.start()
    catalog =
      FreeBookCatalog(OkHttpClient(), server.url("/").toString()) { shelf.byteInputStream() }
  }

  private suspend fun found(
    search: String,
    language: FreeBookLanguage = FreeBookLanguage.English,
  ): List<String> = catalog.books(language, search)!!.books.map { it.identifier }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `the shelf shows the books of the language, in the order of the file`() = runTest {
    assertEquals(
      expected =
        listOf(
          FreeBook(
            identifier = "adventures_holmes",
            title = "Adventures of Sherlock Holmes",
            author = "Sir Arthur Conan Doyle",
            rating = FreeBookRating(average = 4.8, reviews = 13),
          ),
          FreeBook("emma_librivox", "Emma", "Jane Austen", FreeBookRating(5.0, 6)),
          FreeBook("time_machine", "Time Machine", "H. G. Wells"),
          FreeBook("beowulf", "Beowulf", author = null),
        ),
      actual = catalog.books(FreeBookLanguage.English)!!.books,
    )
    assertEquals(
      expected = listOf("faust_1", "misere"),
      actual = catalog.books(FreeBookLanguage.German)!!.books.map { it.identifier },
    )
  }

  @Test
  fun `a language without a book has an empty shelf`() = runTest {
    assertEquals(
      expected = FreeBookPage(emptyList(), hasMore = false),
      actual = catalog.books(FreeBookLanguage.Polish),
    )
  }

  @Test
  fun `a book shows the cover of the archive`() {
    assertEquals(
      "https://archive.org/services/img/adventures_holmes",
      FreeBook("adventures_holmes", "The Adventures of Sherlock Holmes", null).coverUrl,
    )
  }

  @Test
  fun `a shelf with more books than one page has more`() = runTest {
    shelf = (1..101).joinToString("\n") { "en\tbook_$it\tBook $it\t\t\t\t" }

    val first = catalog.books(FreeBookLanguage.English)!!
    val second = catalog.books(FreeBookLanguage.English, page = 2)!!

    assertEquals(100, first.books.size)
    assertTrue(first.hasMore)
    assertEquals(listOf("book_101"), second.books.map { it.identifier })
    assertFalse(second.hasMore)
  }

  @Test
  fun `a search looks for the start of each word in the title or the author`() = runTest {
    assertEquals(listOf("adventures_holmes"), found("sher doy"))
    assertEquals(listOf("adventures_holmes"), found("Conan"))
    assertEquals(emptyList(), found("lock"))
    assertEquals(emptyList(), found("sherlock austen"))
  }

  @Test
  fun `a search with a hyphen or a comma looks for its words`() = runTest {
    assertEquals(listOf("emma_librivox"), found("austen, jane"))
    assertEquals(listOf("time_machine"), found("time-machine"))
  }

  @Test
  fun `a search without accents finds a title with accents`() = runTest {
    assertEquals(listOf("misere"), found("misere", FreeBookLanguage.German))
    assertEquals(listOf("misere"), found("MISÈRE", FreeBookLanguage.German))
  }

  @Test
  fun `a search for nothing is the shelf`() = runTest {
    assertEquals(4, found("  ").size)
  }

  @Test
  fun `a genre shows its books`() = runTest {
    assertEquals(
      expected = listOf("adventures_holmes", "time_machine"),
      actual =
        catalog.books(FreeBookLanguage.English, genre = FreeBookGenre.Adventure)!!.books.map {
          it.identifier
        },
    )
    assertEquals(
      expected = listOf("time_machine"),
      actual =
        catalog
          .books(FreeBookLanguage.English, search = "wells", genre = FreeBookGenre.ScienceFiction)!!
          .books
          .map { it.identifier },
    )
    assertEquals(
      expected = emptyList(),
      actual = catalog.books(FreeBookLanguage.English, genre = FreeBookGenre.Horror)!!.books,
    )
  }

  @Test
  fun `the file of the app has a book for each language and each genre`() = runTest {
    val file = java.io.File("src/main/assets/free_books.tsv")
    val catalog = FreeBookCatalog(OkHttpClient(), server.url("/").toString()) { file.inputStream() }

    FreeBookLanguage.entries.forEach { language ->
      assertTrue(catalog.books(language)!!.books.isNotEmpty(), "$language")
    }
    FreeBookGenre.entries.forEach { genre ->
      assertTrue(catalog.books(FreeBookLanguage.English, genre = genre)!!.hasMore, "$genre")
    }
  }

  @Test
  fun `the title of a book loses the number of its recording`() {
    assertEquals("Emma", "Emma (version 2)".withoutVersion())
    assertEquals("Emma (Dramatic Reading)", "Emma (Dramatic Reading)".withoutVersion())
  }

  @Test
  fun `a description is plain text without the lines about LibriVox`() {
    val description =
      listOf(
        "<a href=\"http://librivox.org/\">Librivox</a> recording of the Adventures of Sherlock Holmes.<br /><br />" +
          "Twelve stories by Doyle &amp; his &quot;famous&quot; detective.&#39;<p>A second part.</p>" +
          "For further information, including links, please go to the LibriVox catalog page.<br />" +
          "For more free audiobooks, please visit librivox.org.",
      )

    assertEquals(
      "Twelve stories by Doyle & his \"famous\" detective.'\n\nA second part.",
      description.toDescription(),
    )
  }

  @Test
  fun `a book without a description has none`() {
    assertNull(listOf("LibriVox recording of Emma.").toDescription())
    assertNull(emptyList<String>().toDescription())
  }

  @Test
  fun `a shelf the app can't read can't load`() = runTest {
    val catalog =
      FreeBookCatalog(OkHttpClient(), server.url("/").toString()) {
        throw java.io.IOException("no file")
      }

    assertNull(catalog.books(FreeBookLanguage.English))
  }

  @Test
  fun `the chapters of a book are its smallest audio files, in the order of their names`() =
    runTest {
      server.enqueue(MockResponse(body = METADATA))

      val detail = catalog.detail("adventures_holmes")

      assertEquals("/metadata/adventures_holmes", server.takeRequest().url.encodedPath)
      assertEquals(
        FreeBookDetail(
          book =
            FreeBook(
              identifier = "adventures_holmes",
              title = "The Adventures of Sherlock Holmes",
              author = "Sir Arthur Conan Doyle",
            ),
          chapters =
            listOf(
              FreeBookChapter(
                url = "https://archive.org/download/adventures_holmes/a%20first%20one_64kb.mp3",
                name = "a first one_64kb.mp3",
                duration = 2479.6.seconds,
                size = 0,
              ),
              FreeBookChapter(
                url = "https://archive.org/download/adventures_holmes/holmes_01_64kb.mp3",
                name = "01 - A Scandal in Bohemia",
                duration = 65.minutes + 6.seconds,
                size = 31254215,
              ),
              FreeBookChapter(
                url = "https://archive.org/download/adventures_holmes/holmes_02_64kb.mp3",
                name = "02 - The Red-Headed League",
                duration = 1.hours + 5.minutes + 6.seconds,
                size = 28373224,
              ),
            ),
        ),
        detail,
      )
      assertEquals(2.hours + 10.minutes + 12.seconds + 2479.6.seconds, detail?.duration)
    }

  @Test
  fun `a book with wrong track numbers keeps the order of its file names`() = runTest {
    server.enqueue(MockResponse(body = METADATA_WRONG_TRACKS))

    val detail = catalog.detail("winnetou1_librivox")

    assertEquals(
      listOf("Kapitel 3, Teil 2", "Kapitel 3, Teil 3", "Kapitel 3, Teil 4"),
      detail?.chapters?.map { it.name },
    )
  }

  @Test
  fun `a book without the smallest files takes the next format`() = runTest {
    server.enqueue(MockResponse(body = METADATA.replace("64Kbps MP3", "Ogg Vorbis")))

    val detail = catalog.detail("adventures_holmes")

    assertEquals(
      listOf(
        "https://archive.org/download/adventures_holmes/holmes_01.mp3",
        "https://archive.org/download/adventures_holmes/holmes_02.mp3",
      ),
      detail?.chapters?.map { it.url },
    )
    assertEquals(listOf(3906.74.seconds, 3546.64.seconds), detail?.chapters?.map { it.duration })
  }

  @Test
  fun `an item without audio files is no book`() = runTest {
    server.enqueue(
      MockResponse(
        body =
          """
          |{"metadata":{"identifier":"a_collection","title":"A collection"},
          |"files":[{"name":"a_collection_meta.xml","format":"Metadata"}]}
          """
            .trimMargin(),
      ),
    )

    assertNull(catalog.detail("a_collection"))
  }

  @Test
  fun `an item whose files name no format is no book`() = runTest {
    server.enqueue(
      MockResponse(
        body =
          """
          |{"metadata":{"identifier":"a_collection","title":"A collection"},
          |"files":[{"name":"a_collection.txt"}]}
          """
            .trimMargin(),
      ),
    )

    assertNull(catalog.detail("a_collection"))
  }

  @Test
  fun `a length that is no time is unknown`() {
    assertNull(parseLength("NaN"))
    assertNull(parseLength("Infinity"))
    assertNull(parseLength("-5"))
    assertNull(parseLength("soon"))
  }

  @Test
  fun `an item the archive doesn't know is no book`() = runTest {
    server.enqueue(MockResponse(body = "{}"))

    assertNull(catalog.detail("unknown"))
  }

  @Test
  fun `a book the archive doesn't send can't load`() = runTest {
    server.enqueue(MockResponse(code = 500))

    assertNull(catalog.detail("adventures_holmes"))
  }
}

// format: recorded from archive.org and cut down, the creators stand for the three shapes
private const val SEARCH =
  """{"responseHeader":{"status":0,"QTime":35},"response":{"numFound":3,"start":0,"docs":[
{"creator":"Sir Arthur Conan Doyle","identifier":"adventures_holmes","title":"The Adventures of Sherlock Holmes"},
{"creator":["Jacob Grimm","Wilhelm Grimm"],"identifier":"grimms_english_librivox","title":"Grimms' Fairy Tales"},
{"identifier":"ghost_stories_001_librivox","title":"Ghosts"}]}}"""

// format: recorded from archive.org and cut down. The length of a file made from another one is a
// clock.
private const val METADATA =
  """{"created":1700000000,"metadata":{"identifier":"adventures_holmes","title":"The Adventures of Sherlock Holmes",
"creator":"Sir Arthur Conan Doyle","runtime":"10:17:59","collection":["librivoxaudio","audio_bookspoetry"]},
"files":[
{"name":"holmes_02.mp3","source":"original","format":"VBR MP3","title":"02 - The Red-Headed League","track":"2/12","size":"56746318","length":"3546.64","external-identifier":["urn:a","urn:b"]},
{"name":"holmes_02_64kb.mp3","source":"derivative","format":"64Kbps MP3","title":"02 - The Red-Headed League","original":"holmes_02.mp3","size":"28373224","length":"1:05:06"},
{"name":"holmes_01.mp3","source":"original","format":"VBR MP3","title":"01 - A Scandal in Bohemia","track":"1/12","size":"62507949","length":"3906.74"},
{"name":"holmes_01_64kb.mp3","source":"derivative","format":"64Kbps MP3","title":"01 - A Scandal in Bohemia","original":"holmes_01.mp3","size":"31254215","length":"65:06"},
{"name":"a first one_64kb.mp3","source":"derivative","format":"64Kbps MP3","length":"2479.6"},
{"name":"holmes.png","source":"derivative","format":"PNG","size":"1234"},
{"name":"adventures_holmes_meta.xml","source":"original","format":"Metadata","size":"2811"}]}"""

// format: recorded from archive.org and cut down. The track of the third part is 17, not 9.
private const val METADATA_WRONG_TRACKS =
  """{"metadata":{"identifier":"winnetou1_librivox","title":"Winnetou I","creator":"Karl May"},
"files":[
{"name":"winnetou1_08_may.mp3","source":"original","format":"VBR MP3","title":"Kapitel 3, Teil 2","track":"8/27","size":"30315330","length":"1894.7"},
{"name":"winnetou1_08_may_64kb.mp3","source":"derivative","title":"Kapitel 3, Teil 2","length":"31:34","format":"64Kbps MP3","original":"winnetou1_08_may.mp3","size":"15157834"},
{"name":"winnetou1_09_may.mp3","source":"original","format":"VBR MP3","title":"Kapitel 3, Teil 3","size":"35712344","length":"2232.02","track":"17"},
{"name":"winnetou1_09_may_64kb.mp3","source":"derivative","title":"Kapitel 3, Teil 3","length":"37:12","format":"64Kbps MP3","original":"winnetou1_09_may.mp3","size":"17856388"},
{"name":"winnetou1_10_may.mp3","source":"original","format":"VBR MP3","title":"Kapitel 3, Teil 4","track":"10/27","size":"39370880","length":"2460.63"},
{"name":"winnetou1_10_may_64kb.mp3","source":"derivative","title":"Kapitel 3, Teil 4","length":"41:00","format":"64Kbps MP3","original":"winnetou1_10_may.mp3","size":"19685586"}]}"""

private fun rating(
  average: Double,
  reviews: Int,
) = FreeBookRating(average, reviews)
