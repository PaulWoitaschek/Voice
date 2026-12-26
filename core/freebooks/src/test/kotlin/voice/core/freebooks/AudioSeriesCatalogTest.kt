package voice.core.freebooks

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import voice.core.settings.FreeBookLanguage

@RunWith(AndroidJUnit4::class)
class AudioSeriesCatalogTest {

  private val server = MockWebServer()
  private lateinit var catalog: AudioSeriesCatalog
  private lateinit var wolf: FreeBook

  @Before
  fun setUp() {
    server.start()
    val feedUrl = server.url("/wolf").toString()
    val list =
      """
      en\twolf-359\t$feedUrl\tWolf 359\tKinda Evil Genius\thttps://host.test/wolf.jpg
      de\terdsee\thttps://host.test/erdsee\tErdsee\tARD\thttps://host.test/erdsee.jpg
      en\tsherlock-and-co\thttps://host.test/sherlock\tSherlock & Co.\tGoalhanger\thttps://host.test/s.jpg
      en\tbaker-street\thttps://host.test/baker\tBaker Street\tSherlock Radio\thttps://host.test/b.jpg
      """
        .trimIndent()
        .replace("\\t", "\t")
    catalog = AudioSeriesCatalog(OkHttpClient()) { list.byteInputStream() }
    wolf =
      FreeBook(
        identifier = "wolf-359",
        title = "Wolf 359",
        author = "Kinda Evil Genius",
        feedUrl = feedUrl,
        coverUrl = "https://host.test/wolf.jpg",
      )
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `the shelf shows English series in catalog order`() = runTest {
    assertEquals(
      expected = listOf("wolf-359", "sherlock-and-co", "baker-street"),
      actual = catalog.series(FreeBookLanguage.English)!!.map { it.identifier },
    )
    assertEquals(expected = wolf, actual = catalog.series(FreeBookLanguage.English)!!.first())
  }

  @Test
  fun `the German shelf shows only German series`() = runTest {
    assertEquals(
      expected = listOf("erdsee"),
      actual = catalog.series(FreeBookLanguage.German)!!.map { it.identifier },
    )
  }

  @Test
  fun `the languages match the series in the app`() {
    val file = java.io.File("src/main/assets/audio_series.tsv")
    val languages = file.readLines().map { it.substringBefore('\t') }.toSet()
    assertEquals(languages, FreeBookLanguage.entries.map { it.code }.toSet())
  }

  @Test
  fun `search finds word prefixes without accents across the title and creator`() = runTest {
    val list = "de\tinsel\thttps://host.test/feed\tDie Insel\tLéon\tcover"
    val catalog = AudioSeriesCatalog(OkHttpClient()) { list.byteInputStream() }
    assertEquals(
      listOf("insel"),
      catalog.series(FreeBookLanguage.German, "leo, ins")!!.map { it.identifier },
    )
  }

  @Test
  fun `the full series description keeps paragraphs after a link to more information`() = runTest {
    val body =
      feed(*fullEpisodes(1))
        .replace(
          "Life aboard a space station.",
          "Earth &amp; Mars.<br>For further information visit our site.",
        )
    server.enqueue(MockResponse(body = body))
    assertEquals(
      "Earth & Mars.\n\nFor further information visit our site.",
      catalog.detail(wolf)!!.description,
    )
  }

  @Test
  fun `invalid episode lengths do not count toward the total`() = runTest {
    val episodes = listOf("NaN", "Infinity", "-5", "soon").map { FeedEpisode(it, duration = it) }
    server.enqueue(MockResponse(body = feed(*episodes.toTypedArray())))
    assertEquals(kotlin.time.Duration.ZERO, catalog.detail(wolf)!!.duration)
  }

  @Test
  fun `search sherlock, only series with Sherlock in the title or the maker`() = runTest {
    assertEquals(
      expected = listOf("sherlock-and-co", "baker-street"),
      actual = catalog.series(FreeBookLanguage.English, "sherlock")!!.map { it.identifier },
    )
  }

  @Test
  fun `search for something that doesn't exist, no series`() = runTest {
    assertEquals(
      expected = emptyList(),
      actual = catalog.series(FreeBookLanguage.English, "qwertz"),
    )
  }

  @Test
  fun `the shelf shows its covers and titles without a request to a host`() = runTest {
    val _ = catalog.series(FreeBookLanguage.English)

    assertEquals(expected = 0, actual = server.requestCount)
  }

  @Test
  fun `a series shows the cover of the list and is a book of its own kind`() {
    assertEquals(expected = "https://host.test/wolf.jpg", actual = wolf.coverUrl)
    assertEquals(expected = "podcast://series/wolf-359", actual = wolf.id.value)
  }

  @Test
  fun `tap a cover, the sheet with the episodes, the length and the text`() = runTest {
    server.enqueue(MockResponse(body = feed(*fullEpisodes(3))))

    val detail = catalog.detail(wolf)!!

    assertEquals(expected = wolf, actual = detail.book)
    assertEquals(expected = 3, actual = detail.chapters.size)
    assertEquals(expected = 30.minutes, actual = detail.duration)
    assertEquals(expected = "Life aboard a space station.", actual = detail.description)
    assertEquals(
      expected = FreeBookChapter(url("1"), "Episode 1", 10.minutes, 1000, guid = "1"),
      actual = detail.chapters.first(),
    )
  }

  @Test
  fun `the sheet, a feed with the mark explicit, explicit`() = runTest {
    listOf("yes", "true", "Explicit").forEach { mark ->
      server.enqueue(MockResponse(body = feed(*fullEpisodes(1), explicit = mark)))

      assertTrue(catalog.detail(wolf)!!.explicit)
    }
  }

  @Test
  fun `the sheet, a feed without the mark, no explicit`() = runTest {
    listOf("no", "false", "clean", null).forEach { mark ->
      server.enqueue(MockResponse(body = feed(*fullEpisodes(1), explicit = mark)))

      assertFalse(catalog.detail(wolf)!!.explicit)
    }
  }

  @Test
  fun `the sheet, without a network, the series can't load`() = runTest {
    server.close()

    assertNull(catalog.detail(wolf))
  }

  @Test
  fun `a host that answers with an error or with no feed is no series`() = runTest {
    server.enqueue(MockResponse(code = 503))
    server.enqueue(MockResponse(body = "<html><body>Sign in to the Wi-Fi</body></html>"))
    server.enqueue(MockResponse(body = "no feed <"))

    assertNull(catalog.detail(wolf))
    assertNull(catalog.detail(wolf))
    assertNull(catalog.detail(wolf))
  }

  @Test
  fun `a feed with a trailer, 10 episodes and a bonus episode, add the series, a book with 10 chapters, chapter 1 is episode 1`() =
    runTest {
      val episodes =
        listOf(FeedEpisode("Bonus: Bloopers", type = "bonus", number = 11)) +
          fullEpisodes(10).map {
            FeedEpisode(
              it.title,
              it.file,
              number = it.number,
              type = "full",
              published = it.published,
            )
          } +
          FeedEpisode("Trailer", type = "trailer", published = "Sun, 01 Nov 2026 05:00:00 GMT")
      server.enqueue(MockResponse(body = feed(*episodes.toTypedArray())))

      val chapters = catalog.detail(wolf)!!.chapters

      assertEquals(expected = (1..10).map { "Episode $it" }, actual = chapters.map { it.name })
    }

  @Test
  fun `a feed with two seasons, the newest episode first, add the series, season 1 episode 1 is chapter 1, then season 2`() =
    runTest {
      // format: the host published all episodes of a season at the same time
      val episodes =
        listOf(2 to 2, 2 to 1, 1 to 2, 1 to 1).map { (season, number) ->
          FeedEpisode("S$season E$number", season = season, number = number)
        }
      server.enqueue(MockResponse(body = feed(*episodes.toTypedArray())))

      val chapters = catalog.detail(wolf)!!.chapters

      assertEquals(
        expected = listOf("S1 E1", "S1 E2", "S2 E1", "S2 E2"),
        actual = chapters.map { it.name },
      )
    }

  @Test
  fun `a feed without numbers, add the series, the oldest episode is chapter 1`() = runTest {
    server.enqueue(
      MockResponse(
        body =
          feed(
            FeedEpisode("Third", published = "Thu, 3 Dec 2026 05:00:00 -0000"),
            FeedEpisode("First", published = "Tue, 01 Dec 2026 05:00:00 GMT"),
            FeedEpisode("Second", published = "2 Dec 2026 05:00:00 +0100"),
          ),
      ),
    )

    val chapters = catalog.detail(wolf)!!.chapters

    assertEquals(expected = listOf("First", "Second", "Third"), actual = chapters.map { it.name })
  }

  @Test
  fun `a feed that numbers only some episodes, or one number twice, goes by the dates`() = runTest {
    server.enqueue(
      MockResponse(
        body =
          feed(
            FeedEpisode("Mini episode", published = "Thu, 03 Dec 2026 05:00:00 GMT"),
            FeedEpisode("Two", number = 2, published = "Wed, 02 Dec 2026 05:00:00 GMT"),
            FeedEpisode("One", number = 1, published = "Tue, 01 Dec 2026 05:00:00 GMT"),
          ),
      ),
    )
    server.enqueue(
      MockResponse(
        body =
          feed(
            FeedEpisode("Part two", number = 1, published = "Wed, 02 Dec 2026 05:00:00 GMT"),
            FeedEpisode("Part one", number = 1, published = "Tue, 01 Dec 2026 05:00:00 GMT"),
          ),
      ),
    )

    assertEquals(
      expected = listOf("One", "Two", "Mini episode"),
      actual = catalog.detail(wolf)!!.chapters.map { it.name },
    )
    assertEquals(
      expected = listOf("Part one", "Part two"),
      actual = catalog.detail(wolf)!!.chapters.map { it.name },
    )
  }

  @Test
  fun `a feed without dates and numbers has its last episode as chapter 1`() = runTest {
    server.enqueue(
      MockResponse(
        body = feed(FeedEpisode("New", published = null), FeedEpisode("Old", published = "soon")),
      ),
    )

    assertEquals(
      expected = listOf("Old", "New"),
      actual = catalog.detail(wolf)!!.chapters.map { it.name },
    )
  }

  @Test
  fun `a feed with only a trailer is no series`() = runTest {
    server.enqueue(MockResponse(body = feed(FeedEpisode("Trailer", type = "trailer"))))

    assertNull(catalog.detail(wolf))
  }

  @Test
  fun `an episode without a length has none and a clock is a length`() = runTest {
    server.enqueue(
      MockResponse(
        body =
          feed(
            FeedEpisode("One", number = 1, duration = "00:40:00"),
            FeedEpisode("Two", number = 2, duration = null),
          ),
      ),
    )

    assertEquals(expected = 40.minutes, actual = catalog.detail(wolf)!!.duration)
  }

  @Test
  fun `a series skips trailers and bonus episodes marked only in the title`() = runTest {
    server.enqueue(
      MockResponse(
        body =
          feed(
            FeedEpisode("Trailer: The island"),
            FeedEpisode("Bonus - Behind the scenes"),
            FeedEpisode("The island"),
          ),
      ),
    )
    assertEquals(listOf("The island"), catalog.detail(wolf)!!.chapters.map { it.name })
  }

  @Test
  fun `a feed cannot play a file from the phone`() = runTest {
    server.enqueue(
      MockResponse(body = feed(*fullEpisodes(1)).replace("https://host.test/", "file:///")),
    )
    assertNull(catalog.detail(wolf))
  }

  @Test
  fun `an episode can mark a series explicit`() = runTest {
    val body =
      feed(*fullEpisodes(1)).replace("</item>", "<itunes:explicit>yes</itunes:explicit></item>")
    server.enqueue(MockResponse(body = body))
    assertTrue(catalog.detail(wolf)!!.explicit)
  }

  @Test
  fun `a feed without seasons uses dates before numbers`() = runTest {
    server.enqueue(
      MockResponse(
        body =
          feed(
            FeedEpisode("Later", number = 1, published = "2 Dec 2026 05:00:00 GMT"),
            FeedEpisode("First", number = 2, published = "1 Dec 2026 05:00:00 GMT"),
          ),
      ),
    )
    assertEquals("First", catalog.detail(wolf)!!.chapters.first().name)
  }
}
