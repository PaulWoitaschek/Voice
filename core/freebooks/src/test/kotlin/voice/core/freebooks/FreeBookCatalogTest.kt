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
import mockwebserver3.SocketEffect.CloseSocket
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before

class FreeBookCatalogTest {

  private val server = MockWebServer()
  private lateinit var catalog: FreeBookCatalog

  @Before
  fun setUp() {
    server.start()
    catalog = FreeBookCatalog(OkHttpClient(), server.url("/").toString())
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `the shelf asks for the most downloaded books of the language`() = runTest {
    server.enqueue(MockResponse(body = SEARCH))

    val _ = catalog.books(FreeBookLanguage.German)

    val url = server.takeRequest().url
    assertEquals("/advancedsearch.php", url.encodedPath)
    assertEquals(
      "collection:librivoxaudio AND mediatype:audio AND language:(German OR ger OR deu) AND NOT title:(collection OR sammlung)",
      url.queryParameter("q"),
    )
    assertEquals(
      listOf("identifier", "title", "creator", "avg_rating", "num_reviews"),
      url.queryParameterValues("fl[]"),
    )
    assertEquals("downloads desc", url.queryParameter("sort[]"))
    assertEquals("json", url.queryParameter("output"))
    assertEquals("1", url.queryParameter("page"))
  }

  @Test
  fun `a book has one author, several authors or none`() = runTest {
    server.enqueue(MockResponse(body = SEARCH))

    val page = catalog.books(FreeBookLanguage.English)

    assertEquals(
      FreeBookPage(
        books =
          listOf(
            FreeBook(
              identifier = "adventures_holmes",
              title = "The Adventures of Sherlock Holmes",
              author = "Sir Arthur Conan Doyle",
            ),
            FreeBook(
              identifier = "grimms_english_librivox",
              title = "Grimms' Fairy Tales",
              author = "Jacob Grimm, Wilhelm Grimm",
            ),
            FreeBook(identifier = "ghost_stories_001_librivox", title = "Ghosts", author = null),
          ),
        hasMore = false,
      ),
      page,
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
    server.enqueue(MockResponse(body = SEARCH.replace("\"numFound\":3", "\"numFound\":501")))
    server.enqueue(MockResponse(body = SEARCH.replace("\"numFound\":3", "\"numFound\":501")))

    assertTrue(catalog.books(FreeBookLanguage.English)!!.hasMore)
    assertFalse(catalog.books(FreeBookLanguage.English, page = 2)!!.hasMore)
    val _ = server.takeRequest()
    assertEquals("2", server.takeRequest().url.queryParameter("page"))
  }

  @Test
  fun `a search looks for the start of each word in the title or the author`() {
    assertEquals(
      "collection:librivoxaudio AND mediatype:audio AND language:(English OR eng) AND NOT title:(collection OR sammlung)" +
        " AND (title:(sherl*) OR creator:(sherl*))" +
        " AND (title:(doy*) OR creator:(doy*))",
      catalogQuery(FreeBookLanguage.English, "  Sherl   Doy "),
    )
  }

  @Test
  fun `a search with a hyphen or a comma looks for its words`() {
    assertEquals(
      catalogQuery(FreeBookLanguage.English, "red headed doyle"),
      catalogQuery(FreeBookLanguage.English, "Red-Headed, Doyle"),
    )
  }

  @Test
  fun `a search in another script keeps its letters`() {
    assertEquals(
      "collection:librivoxaudio AND mediatype:audio AND language:(German OR ger OR deu) AND NOT title:(collection OR sammlung)" +
        " AND (title:(märch*) OR creator:(märch*))",
      catalogQuery(FreeBookLanguage.German, "Märch"),
    )
  }

  @Test
  fun `a search for nothing is the shelf`() {
    assertEquals(
      catalogQuery(FreeBookLanguage.English, ""),
      catalogQuery(FreeBookLanguage.English, "   "),
    )
  }

  @Test
  fun `what the listener types can't change the search`() {
    assertEquals(
      catalogQuery(FreeBookLanguage.English, "a or language x q"),
      catalogQuery(FreeBookLanguage.English, """a) OR language:(x) "q"*?\/"""),
    )
  }

  @Test
  fun `the shelf leaves out the collections`() {
    assertTrue(
      catalogQuery(FreeBookLanguage.English, "")
        .endsWith(" AND NOT title:(collection OR sammlung)"),
    )
  }

  @Test
  fun `a genre asks for books with one of its words as a subject`() {
    assertEquals(
      "collection:librivoxaudio AND mediatype:audio AND language:(English OR eng)" +
        " AND NOT title:(collection OR sammlung)" +
        " AND subject:(\"science fiction\" OR \"scifi\" OR \"ciencia ficción\")" +
        " AND (title:(mars*) OR creator:(mars*))",
      catalogQuery(FreeBookLanguage.English, "mars", FreeBookGenre.ScienceFiction),
    )
  }

  @Test
  fun `a book with several recordings shows the best rated one, at the place of the first`() {
    val first = FreeBook("holmes_1", "The Adventures of Sherlock Holmes", "Doyle", rating(3.89, 36))
    val emma = FreeBook("emma", "Emma", "Jane Austen")
    val best =
      FreeBook(
        "holmes_2",
        "Adventures of Sherlock Holmes",
        "Sir Arthur Conan Doyle",
        rating(4.82, 13),
      )
    val few =
      FreeBook("holmes_3", "The Adventures of Sherlock Holmes", "A. C. Doyle", rating(5.0, 1))

    assertEquals(listOf(best, emma), listOf(first, emma, best, few).oneRecordingPerBook())
  }

  @Test
  fun `two books with the same title by two authors are two books`() {
    val books =
      listOf(FreeBook("a", "Poems", "Emily Dickinson"), FreeBook("b", "Poems", "John Keats"))

    assertEquals(books, books.oneRecordingPerBook())
  }

  @Test
  fun `a title loses the number of its recording`() = runTest {
    server.enqueue(
      MockResponse(
        body =
          SEARCH.replace(
            "\"title\":\"Ghosts\"",
            "\"title\":\"Ghosts (version 3)\",\"avg_rating\":4.5,\"num_reviews\":2",
          ),
      ),
    )

    assertEquals(
      FreeBook("ghost_stories_001_librivox", "Ghosts", null, rating(4.5, 2)),
      catalog.books(FreeBookLanguage.English)!!.books.last(),
    )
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
  fun `a shelf the archive doesn't send can't load`() = runTest {
    server.enqueue(MockResponse(code = 503))
    server.enqueue(MockResponse.Builder().onResponseStart(CloseSocket()).build())
    server.enqueue(MockResponse(body = "<html>Busy</html>"))

    assertNull(catalog.books(FreeBookLanguage.English))
    assertNull(catalog.books(FreeBookLanguage.English))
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
