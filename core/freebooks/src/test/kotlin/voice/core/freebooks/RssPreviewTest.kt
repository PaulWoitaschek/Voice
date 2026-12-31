package voice.core.freebooks

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RssPreviewTest {

  private val url = "https://host.test/show?token=a%2Bb&one=1"

  @Test
  fun `a personal link includes access to the subscription, preview works without signing in`() =
    runTest {
      val xml =
        feed(FeedEpisode("Chapter", season = 2))
          .replace(
            "<channel>",
            """<channel>
          <itunes:author>Publisher &amp; Co.</itunes:author>
          <itunes:image href="https://host.test/show.jpg"/>
        """,
          )
          .replace("Chapter.mp3", "Chapter.mp3?key=a%2Bb&amp;x=1")

      val preview = catalog(xml).preview("  HTTPS://HOST.TEST:443/show?token=a%2Bb&one=1#about  ")
      val feed = assertIs<RssPreview.Ready>(preview).feed
      assertEquals(url, feed.url)
      assertEquals("Wolf 359", feed.title)
      assertEquals("Publisher & Co.", feed.author)
      assertEquals("https://host.test/show.jpg", feed.coverUrl)
      assertEquals(2, feed.episodes.single().season)
      assertEquals("https://host.test/Chapter.mp3?key=a%2Bb&x=1", feed.episodes.single().url)
    }

  @Test
  fun `a midnight release keeps the date from the feed and sorts by instant`() = runTest {
    val xml =
      feed(
        FeedEpisode("Second", published = "Mon, 14 Dec 2026 23:30:00 GMT"),
        FeedEpisode("First", published = "Tue, 15 Dec 2026 00:00:00 +0100"),
      )
    val episodes = assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed.episodes
    assertEquals(listOf("First", "Second"), episodes.map { it.name })
    assertEquals(listOf("2026-12-15", "2026-12-14"), episodes.map { it.published })
  }

  @Test
  fun `a named time zone keeps the publication date`() = runTest {
    val xml = feed(FeedEpisode("Release", published = "Tue, 15 Dec 2026 23:30:00 PST"))
    val episode = assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed.episodes.single()
    assertEquals("2026-12-15", episode.published)
  }

  @Test
  fun `the feed lists episode 3 before 2 and 1, Voice starts with episode 1`() = runTest {
    val xml = feed(FeedEpisode("Trailer"), *fullEpisodes(3))
    val feed = assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed
    assertEquals(listOf("Episode 1", "Episode 2", "Episode 3"), feed.episodes.map { it.name })
    assertEquals("https://host.test/cover.jpg", feed.coverUrl)
    assertNull(feed.author)
  }

  @Test
  fun `a serial feed keeps bonus episodes available outside the numbered season`() = runTest {
    val xml =
      feed(
        FeedEpisode("Second", season = 1, number = 2),
        FeedEpisode("Interview", season = 1, number = 3, type = "bonus"),
        FeedEpisode("First", season = 1, number = 1),
        FeedEpisode("Extra (Bonus-Folge)", season = 1, number = 4, type = "full"),
      )
    val feed = assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed
    val stories = feed.stories(emptySet())
    assertEquals(3, stories.size)
    assertEquals(listOf(1, 2), stories.single { it.season == 1 }.episodes.map { it.number })
    assertEquals("2026-12-01", feed.episodes.first().published)
  }

  @Test
  fun `a serial feed without season tags is one book and an episodic feed lists each story`() =
    runTest {
      val xml = feed(*fullEpisodes(3))
      val serial = assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed
      val episodic =
        assertIs<RssPreview.Ready>(catalog(xml.replace("serial", "episodic")).preview(url)).feed
      assertEquals(RssStory("Wolf 359", serial.episodes), serial.stories(emptySet()).single())
      assertEquals(3, episodic.stories(emptySet()).size)
    }

  @Test
  fun `an Acast feed with a script before the channel opens from the catalog and a personal link`() =
    runTest {
      val script =
        """<script src="https://host.test/feed.js" xmlns="http://www.w3.org/1999/xhtml"></script>"""
      val xml = feed(FeedEpisode("Chapter")).replace("<channel>", "$script<channel>")
      val catalog = catalog(xml)

      assertEquals("Chapter", catalog.feed(url)?.episodes?.single()?.name)
      val preview = assertIs<RssPreview.Ready>(catalog.preview(url))
      assertEquals("Chapter", preview.feed.episodes.single().name)
    }

  @Test
  fun `other elements before the channel still make a feed invalid`() = runTest {
    val xml = feed(FeedEpisode("Chapter"))
    listOf("<script/>", """<link xmlns="http://www.w3.org/1999/xhtml"/>""").forEach { element ->
      val catalog = catalog(xml.replace("<channel>", "$element<channel>"))
      assertEquals(RssPreview.InvalidLink, catalog.preview(url))
    }
  }

  @Test
  fun `the link opens a web page`() = runTest {
    val page = "<html><body><title>Show</title></body></html>"
    assertEquals(RssPreview.InvalidLink, catalog(page).preview(url))
  }

  @Test
  fun `the feed contains no playable episode`() = runTest {
    val xml =
      """<rss><channel><title>Show</title>
      <item><enclosure type="video/mp4" url="https://host.test/video.mp4"/></item>
      <item><enclosure type="image/jpeg" url="https://host.test/cover.jpg"/></item>
      <item><enclosure type="audio/mpeg" url="http://host.test/audio.mp3"/></item>
      <item><enclosure type="audio/mpeg" url="file:///audio.mp3"/></item>
      <item><enclosure url="https://host.test/script"/></item>
    </channel></rss>"""
    assertEquals(RssPreview.NoEpisodes, catalog(xml).preview(url))
  }

  @Test
  fun `a missing length stays unknown and a second enclosure keeps the audio`() = runTest {
    val xml =
      """<rss><channel><title>Show</title>
      <image><url>file:///cover.jpg</url></image>
      <item>
        <enclosure url="https://host.test/audio.mp3?code=1"/>
        <enclosure type="application/pdf" url="https://host.test/notes.pdf"/>
      </item>
    </channel></rss>"""
    val feed = assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed
    assertNull(feed.coverUrl)
    assertEquals(Duration.ZERO, feed.episodes.single().duration)
    assertEquals("", feed.episodes.single().name)
    assertEquals("https://host.test/audio.mp3?code=1", feed.episodes.single().url)
  }

  @Test
  fun `an invalid or insecure link makes no request`() = runTest {
    val client = OkHttpClient.Builder().addInterceptor { error("Unexpected request") }.build()
    val catalog = AudioSeriesCatalog(client) { error("Unexpected catalog lookup") }
    listOf(
        "https://",
        "https:///show",
        "https://host.test/one\nhttps://host.test/two",
        "not a link",
        "http://host.test",
        "file:///a",
        "https://user:pass@host.test",
      )
      .forEach { assertEquals(RssPreview.InvalidLink, catalog.preview(it)) }
  }

  @Test
  fun `a private subscription with only bonus episodes can be added`() = runTest {
    val xml = feed(FeedEpisode("Bonus episode", file = "one", type = "bonus"))
    assertEquals(1, assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed.episodes.size)
  }

  @Test
  fun `titles have a safe length and a provider cannot put an access link in an episode name`() =
    runTest {
      val xml =
        feed(FeedEpisode("Listen at https://host.test/show?secret=one", file = "one"))
          .replace("<title>Wolf 359</title>", "<title>" + "x".repeat(9000) + "</title>")
      val result = assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed
      assertEquals(512, result.title.length)
      assertEquals("", result.episodes.single().name)
    }

  @Test
  fun `catalog series ignore markup in the channel title`() = runTest {
    val xml =
      feed(*fullEpisodes(1)).replace("<title>Wolf 359</title>", "<title><b>Wolf</b></title>")
    assertEquals(1, catalog(xml).feed(url)?.episodes?.size)
  }

  @Test
  fun `a feed and its episodes never use a private address as a title`() = runTest {
    val xml =
      feed(FeedEpisode("Chapter", file = "one"))
        .replace(
          "<title>Chapter</title>",
          "<title>https://host.test/one.mp3?private=1</title>",
        )
    val preview = assertIs<RssPreview.Ready>(catalog(xml).preview(url))
    assertEquals("", preview.feed.episodes.single().name)
    val privateTitle = xml.replace("Wolf 359", "Radio http://host.test/show?token=abc")
    val privateFeed = assertIs<RssPreview.Ready>(catalog(privateTitle).preview(url)).feed
    assertEquals("RSS", privateFeed.title)
    assertEquals("", privateFeed.episodes.single().name)
    val untitled = xml.replace("<title>Wolf 359</title>", "")
    assertEquals(RssPreview.InvalidLink, catalog(untitled).preview(url))
  }

  @Test
  fun `a link after a season marker stays private without splitting the season`() = runTest {
    val xml = feed(FeedEpisode("Mia (S1E1) http://host.test/private", file = "one"))
    val preview = assertIs<RssPreview.Ready>(catalog(xml).preview(url)).feed
    assertEquals("Mia (S1E1)", preview.episodes.single().name)
    assertEquals("Mia", preview.stories(emptySet()).single().series)
  }

  @Test
  fun `a provider does not respond during preview`() = runTest {
    val client = OkHttpClient.Builder().addInterceptor { throw IOException() }.build()
    val catalog = AudioSeriesCatalog(client) { error("Unexpected catalog lookup") }
    assertEquals(RssPreview.Unavailable, catalog.preview(url))
    assertEquals(RssPreview.Unavailable, catalog("", code = 503).preview(url))
  }

  @Test
  fun `an incomplete feed or a document with custom entities cannot become a book`() = runTest {
    val xml = feed(*fullEpisodes(1))
    listOf(
        xml.substringBefore("</channel>"),
        xml.replace("<channel>", """<channel unknown:attribute="1">"""),
        xml.replace("<rss ", """<!DOCTYPE rss [<!ENTITY name "Show">]><rss """),
      )
      .forEach { assertEquals(RssPreview.InvalidLink, catalog(it).preview(url)) }
  }

  private fun catalog(xml: String, code: Int = 200): AudioSeriesCatalog {
    val client =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          assertEquals(url, chain.request().url.toString())
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Response")
            .body(xml.toResponseBody())
            .build()
        }
        .build()
    return AudioSeriesCatalog(client) { error("Unexpected catalog lookup") }
  }
}
