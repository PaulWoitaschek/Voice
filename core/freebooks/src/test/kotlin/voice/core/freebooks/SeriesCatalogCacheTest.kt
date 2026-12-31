package voice.core.freebooks

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeriesCatalogCacheTest {

  @get:Rule val folder = TemporaryFolder()
  private var time = Instant.parse("2026-04-04T10:00:00Z")
  private val clock =
    object : Clock {
      override fun now() = time
    }
  private val requests = mutableListOf<Request>()
  private var status = 200
  private var response = catalogJson("changed")
  private val client =
    OkHttpClient.Builder()
      .addInterceptor { chain ->
        val request = chain.request()
        requests += request
        if (status == 0) throw IOException("offline")
        Response.Builder()
          .request(request)
          .protocol(Protocol.HTTP_1_1)
          .message("Catalog")
          .code(status)
          .header("ETag", "\"v1\"")
          .body(response.toResponseBody())
          .build()
      }
      .build()

  private fun catalog() =
    AudioSeriesCatalog(client, folder.root, clock) { catalogJson("original").byteInputStream() }

  @Test
  fun `search and library lookups read locally before and after a refresh`() = runTest {
    val catalog = catalog()
    assertEquals("original", catalog.series(FreeBookLanguage.English, "orig")!!.single().title)
    assertEquals("original", catalog.find("original")!!.title)
    assertTrue(requests.isEmpty())

    assertTrue(catalog.refreshChangedCatalog())
    assertEquals("changed", catalog.series(FreeBookLanguage.English, "chang")!!.single().title)
    assertNull(catalog.find("original"))
    assertNull(catalog().find("original"))
    assertEquals("changed", catalog().find("changed")!!.title)
    val request = requests.single()
    assertEquals("GET", request.method)
    assertEquals("https://voice.woitaschek.de/catalog/v1/series.json", request.url.toString())
    assertNull(request.header("If-None-Match"))
  }

  @Test
  fun `only one check a day across visits and restarts and unchanged data keeps the last catalog`() =
    runTest {
      val catalog = catalog()
      val first = async { catalog.refresh() }
      val second = async { catalog.refresh() }
      first.await()
      second.await()
      assertEquals(1, catalog.revision.value)
      time += 23.hours
      assertFalse(catalog().refreshChangedCatalog())
      assertEquals(1, requests.size)

      time += 1.hours
      status = 304
      response = ""
      assertFalse(catalog().refreshChangedCatalog())
      assertEquals(2, requests.size)
      assertEquals("\"v1\"", requests.last().header("If-None-Match"))
      assertEquals("changed", catalog().find("changed")!!.title)
    }

  @Test
  fun `a damaged cache falls back to the bundled file and fetches without an etag`() = runTest {
    assertTrue(catalog().refreshChangedCatalog())
    folder.root.listFiles()!!.single().writeText("broken")
    val restarted = catalog()
    assertEquals("original", restarted.find("original")!!.title)
    assertTrue(restarted.refreshChangedCatalog())
    assertNull(requests.last().header("If-None-Match"))
  }

  @Test
  fun `a valid envelope with a damaged catalog cannot send a stale etag`() = runTest {
    assertTrue(catalog().refreshChangedCatalog())
    val file = folder.root.listFiles()!!.single()
    file.writeText(file.readText().replace("https://host.test/", "http://host.test/"))
    time += 1.days
    val restarted = catalog()
    assertEquals("original", restarted.find("original")!!.title)
    assertTrue(restarted.refreshChangedCatalog())
    assertNull(requests.last().header("If-None-Match"))
  }

  @Test
  fun `a catalog without a language in this app falls back to the bundle`() = runTest {
    assertTrue(catalog().refreshChangedCatalog())
    val file = folder.root.listFiles()!!.single()
    file.writeText(file.readText().replace("\\\"de\\\"", "\\\"fr\\\""))
    val restarted = catalog()
    assertEquals("original", restarted.find("original")!!.title)
    assertFalse(restarted.refreshChangedCatalog())
    time += 1.days
    assertTrue(restarted.refreshChangedCatalog())
    assertNull(requests.last().header("If-None-Match"))
  }

  @Test
  fun `moving the clock back waits one day in the new time`() = runTest {
    assertTrue(catalog().refreshChangedCatalog())
    time -= 3.days
    assertFalse(catalog().refreshChangedCatalog())
    assertEquals(1, requests.size)
    time += 1.days
    assertTrue(catalog().refreshChangedCatalog())
  }

  @Test
  fun `a failed first request keeps the bundle and waits a day before retrying`() = runTest {
    status = 0
    assertFalse(catalog().refreshChangedCatalog())
    assertEquals("original", catalog().find("original")!!.title)
    status = 200
    assertFalse(catalog().refreshChangedCatalog())
    assertEquals(1, requests.size)
    time += 1.days
    assertTrue(catalog().refreshChangedCatalog())
    assertNull(requests.last().header("If-None-Match"))
  }

  @Test
  fun `offline errors and broken replacements keep the last valid list after restart`() = runTest {
    assertTrue(catalog().refreshChangedCatalog())
    for ((code, body) in
      listOf(
        0 to "",
        503 to catalogJson("error"),
        200 to "<html>missing</html>",
        200 to """{"series":[]}""",
        200 to catalogJson("partial").replace("\"de\"", "\"en\""),
        200 to catalogJson("large") + " ".repeat(1_048_576),
      )) {
      time += 1.days
      status = code
      response = body
      assertFalse(catalog().refreshChangedCatalog())
      assertEquals("changed", catalog().find("changed")!!.title)
    }
    assertEquals(7, requests.size)
    time += 1.days
    response = catalogJson("fixed")
    assertTrue(catalog().refreshChangedCatalog())
    assertEquals("fixed", catalog().find("fixed")!!.title)
  }

  private suspend fun AudioSeriesCatalog.refreshChangedCatalog(): Boolean {
    val before = revision.value
    refresh()
    return revision.value != before
  }

  private fun catalogJson(id: String) =
    """
    {"series":[
      {"id":"$id","language":"en","title":"$id","feedUrl":"https://host.test/$id","coverUrl":"https://host.test/en.jpg"},
      {"id":"de-book","language":"de","title":"Buch","feedUrl":"https://host.test/de","coverUrl":"https://host.test/de.jpg"}
    ]}
  """
      .trimIndent()
}

internal fun testCatalog(client: OkHttpClient, listFile: () -> InputStream): AudioSeriesCatalog {
  val context = ApplicationProvider.getApplicationContext<android.content.Context>()
  return AudioSeriesCatalog(client, context.cacheDir, Clock.System, listFile)
}
