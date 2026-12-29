package voice.core.audiobookshelf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.SourceFetchResult
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.toUri
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.login.LibrariesPreviews
import voice.core.data.Book
import voice.core.store.Store

@RunWith(AndroidJUnit4::class)
class ServerCoversTest {

  private val server = MockWebServer()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val cacheDir = createTempDirectory().toFile()
  private lateinit var accountStore: AccountStore
  private lateinit var book: Book
  private val coverUrl
    get() = book.coverUrl!!

  private lateinit var covers: ServerCovers
  private lateinit var imageLoader: ImageLoader

  @Before
  fun setUp() {
    server.start()
    val account = testAccount.copy(serverUrl = server.url("/").toString())
    accountStore = AccountStore(Store(account))
    book = serverBook("item", account)
    covers = ServerCovers(accountStore)
    imageLoader =
      ImageLoader.Builder(context)
        .components {
          add(covers)
          add(OkHttpNetworkFetcherFactory())
        }
        .diskCache { DiskCache.Builder().directory(cacheDir.toOkioPath()).build() }
        .build()
  }

  @After
  fun tearDown() {
    server.close()
    cacheDir.deleteRecursively()
  }

  @Test
  fun `a server book requests a cover that keeps transparent pixels`() = runTest {
    server.enqueue(cover())

    assertEquals(DataSource.NETWORK, fetch().dataSource)
    val request = server.takeRequest()
    assertEquals("/api/items/item/cover", request.url.encodedPath)
    assertEquals("width=800&format=webp", request.url.encodedQuery)
  }

  @Test
  fun `a cached JPEG gives way to WebP and the new cover loads offline`() = runTest {
    val oldKey = "${book.id.value}/cover?ts=0"
    server.enqueue(MockResponse(headers = headersOf("Content-Type", "image/jpeg"), body = "jpeg"))
    assertEquals("image/jpeg", fetch(oldKey).mimeType)

    assertNotNull(imageLoader.diskCache!!.openSnapshot(oldKey)).close()
    server.enqueue(cover())

    assertEquals(DataSource.NETWORK, fetch().dataSource)
    server.close()
    val offline = fetch()
    assertEquals(DataSource.DISK, offline.dataSource)
    assertEquals("image/webp", offline.mimeType)
  }

  @Test
  fun `the sign-in preview requests covers that keep transparent pixels`() = runTest {
    val account = accountStore.data.first()!!
    val previews = LibrariesPreviews(AudiobookshelfHttp(accountStore, OkHttpClient()), context)
    server.enqueue(
      MockResponse(body = """{"libraries":[{"id":"lib","name":"Books","mediaType":"book"}]}"""),
    )
    server.enqueue(
      MockResponse(
        body =
          """{"results":[{"id":"item","libraryId":"lib","mediaType":"book","media":{"metadata":{},"coverPath":"cover.png"}}]}""",
      ),
    )
    server.enqueue(cover())

    val file = previews.load(account, stored = false)!!.covers.single()

    assertEquals("webp", file.extension)
    server.takeRequest()
    server.takeRequest()
    assertEquals("width=400&format=webp", server.takeRequest().url.encodedQuery)
  }

  @Test
  fun `a cover seen before sign-out still loads offline for the same account`() = runTest {
    server.enqueue(cover())
    assertEquals(DataSource.NETWORK, fetch().dataSource)
    server.close()
    val account = accountStore.data.first()!!
    val _ = accountStore.updateData { null }
    val _ = accountStore.updateData { account.copy(loginId = Uuid.random()) }

    assertEquals(DataSource.DISK, fetch().dataSource)
  }

  @Test
  fun `the next account cannot fetch the previous cover from the cache or the server`() = runTest {
    server.enqueue(cover())
    assertEquals(DataSource.NETWORK, fetch().dataSource)
    val _ = accountStore.updateData { it?.copy(userId = "another") }

    assertFailsWith<IOException> { fetch() }
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `a cover that arrives after sign-out stays out of the cache on the next login`() = runTest {
    val account = accountStore.data.first()!!
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          val _ = runBlocking { accountStore.updateData { null } }
          return cover()
        }
      }

    assertFailsWith<IOException> { fetch() }
    server.close()
    val _ = accountStore.updateData { account.copy(loginId = Uuid.random()) }
    assertFailsWith<IOException> { fetch() }
  }

  @Test
  fun `a late preview cannot supply the cover for the next login of the same account`() = runTest {
    val previews = LibrariesPreviews(AudiobookshelfHttp(accountStore, OkHttpClient()), context)
    val account = accountStore.data.first()!!
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          val body =
            when (request.url.encodedPath) {
              "/api/libraries" ->
                """{"libraries":[{"id":"lib","name":"Books","mediaType":"book"}]}"""
              "/api/libraries/lib/items" ->
                """{"results":[{"id":"item","libraryId":"lib","mediaType":"book","media":{"metadata":{},"coverPath":"cover.jpg"}}]}"""
              "/api/items/item/cover" -> {
                if (request.headers["Authorization"] == "Bearer ${account.accessToken}") {
                  val _ = runBlocking { accountStore.updateData { null } }
                  "late"
                } else "fresh"
              }
              else -> return MockResponse(code = 404)
            }
          return MockResponse(body = body)
        }
      }

    val _ = previews.load(account, stored = true)
    assertNull(accountStore.data.first())
    val next = account.copy(loginId = Uuid.random(), accessToken = "new")
    val _ = accountStore.updateData { next }

    assertEquals("fresh", previews.load(next, stored = true)!!.covers.single().readText())
  }

  @Test
  fun `a change of the book on the server loads its cover again`() = runTest {
    server.enqueue(cover())
    server.enqueue(cover())
    assertEquals(DataSource.NETWORK, fetch().dataSource)

    val chapter =
      book.chapters.single().copy(fileLastModified = Instant.fromEpochMilliseconds(3_000))
    val updated = book.copy(chapters = listOf(chapter))
    assertEquals(DataSource.NETWORK, fetch(updated.coverUrl!!).dataSource)
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `a cover shown in the app is kept where the car reads it`() = runTest {
    server.enqueue(cover())

    withContext(Dispatchers.IO) {
      imageLoader.execute(ImageRequest.Builder(context).data(coverUrl).build())
    }

    assertNotNull(imageLoader.diskCache!!.openSnapshot(coverUrl)).close()
  }

  @Test
  fun `a page that isn't a cover isn't kept as the cover`() = runTest {
    server.enqueue(
      MockResponse(code = 200, headers = headersOf("Content-Type", "text/html"), body = "Sign in"),
    )
    val fetcher = covers.create(coverUrl.toUri(), Options(context), imageLoader)!!

    assertFailsWith<IOException> { withContext(Dispatchers.IO) { fetcher.fetch() } }

    assertNull(imageLoader.diskCache!!.openSnapshot(coverUrl))
  }

  private fun cover() =
    MockResponse(code = 200, headers = headersOf("Content-Type", "image/webp"), body = "cover")

  private suspend fun fetch(url: String = coverUrl): SourceFetchResult {
    val fetcher = covers.create(url.toUri(), Options(context), imageLoader)!!
    // platform: the image loader fetches on a background thread
    val result = withContext(Dispatchers.IO) { fetcher.fetch() }
    return (result as SourceFetchResult).also { it.source.close() }
  }
}
