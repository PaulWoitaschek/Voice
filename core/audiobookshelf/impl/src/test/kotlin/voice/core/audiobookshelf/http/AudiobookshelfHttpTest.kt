package voice.core.audiobookshelf.http

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.api.BatchGetRequest

class AudiobookshelfHttpTest {

  @Test
  fun `a queued request cannot use the next login on the same server`() = runTest {
    MockWebServer().use { server ->
      server.start()
      val first = account(server)
      val store = AccountStore(MemoryDataStore(first))
      val api = AudiobookshelfHttp(store, OkHttpClient()).authenticatedApi(first)
      val _ = store.updateData { account(server) }
      server.enqueue(MockResponse(code = 204))

      assertFailsWith<IOException> { api.progress("book") }
      assertEquals(0, server.requestCount)
    }
  }

  @Test
  fun `a token refresh keeps the login and retries with the new token`() = runTest {
    MockWebServer().use { server ->
      server.start()
      val first = account(server)
      val store = AccountStore(MemoryDataStore(first))
      val api = AudiobookshelfHttp(store, OkHttpClient()).authenticatedApi(first)
      server.enqueue(MockResponse(code = 401))
      server.enqueue(MockResponse(body = newTokens))
      server.enqueue(MockResponse(code = 204))

      assertEquals(204, api.progress("book").code())
      assertEquals(first.copy(accessToken = "new", refreshToken = "next"), store.data.first())
      assertEquals("Bearer access", server.takeRequest().headers["Authorization"])
      assertEquals("refresh", server.takeRequest().headers["x-refresh-token"])
      assertEquals("Bearer new", server.takeRequest().headers["Authorization"])
    }
  }

  @Test
  fun `a token refresh cannot replace another login on the same server`() = runTest {
    refreshDuringSwitch(MockResponse(body = newTokens)) { it.copy(userId = "second") }
  }

  @Test
  fun `a token refresh cannot replace a new login of the same listener`() = runTest {
    refreshDuringSwitch(MockResponse(body = newTokens)) { it.copy(loginId = Uuid.random()) }
  }

  @Test
  fun `a token refresh cannot replace another login on another server`() = runTest {
    refreshDuringSwitch(MockResponse(body = newTokens)) { it.copy(serverUrl = "http://other/") }
  }

  @Test
  fun `a rejected refresh cannot invalidate the next login`() = runTest {
    refreshDuringSwitch(MockResponse(code = 403)) { it.copy(userId = "second") }
  }

  @Test
  fun `a token refresh cannot retry the request after sign out`() = runTest {
    refreshDuringSwitch(MockResponse(body = newTokens)) { null }
  }

  private suspend fun refreshDuringSwitch(response: MockResponse, next: (Account) -> Account?) {
    MockWebServer().use { server ->
      server.start()
      val first = account(server)
      val second = next(first)
      val store = AccountStore(MemoryDataStore(first))
      val api = AudiobookshelfHttp(store, OkHttpClient()).authenticatedApi(first)
      server.dispatcher =
        object : Dispatcher() {
          override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.url.encodedPath != "/auth/refresh") return MockResponse(code = 401)
            val _ = runBlocking { store.updateData { second } }
            return response
          }
        }

      val _ = api.progress("book")

      assertEquals(second, store.data.first())
      assertEquals(2, server.requestCount)
    }
  }

  private val newTokens =
    """{"user":{"id":"first","username":"first","accessToken":"new","refreshToken":"next"}}"""

  private fun account(server: MockWebServer) =
    Account(
      serverUrl = server.url("/").toString(),
      userId = "first",
      loginId = Uuid.random(),
      username = "first",
      accessToken = "access",
      refreshToken = "refresh",
      libraryIds = listOf("library"),
      serverVersion = "2.37.1",
    )

  @Test
  fun `a response that doesn't fit into memory as text is read`() = runTest {
    // perf: as text, a response is in memory twice: as its bytes and as the string made from them
    val size = Runtime.getRuntime().maxMemory() / 2
    val server =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(BookWithManyFiles(size))
            .build()
        }
        .build()
    val http = AudiobookshelfHttp(AccountStore(MemoryDataStore<Account?>(null)), server)

    val response = http.api("http://server/").items(BatchGetRequest(listOf("book")))

    assertEquals(listOf("book"), response.libraryItems.map { it.id })
  }

  private class BookWithManyFiles(size: Long) : ResponseBody() {

    private val start =
      """{"libraryItems":[{"id":"book","libraryId":"library","mediaType":"book","libraryFiles":["""
    private val file =
      """{"ino":"649641337522215266","metadata":{"filename":"Chapter.mp3","size":1}},"""
    private val end = """{}],"media":{"metadata":{}}}]}"""
    private val files = size / file.length

    override fun contentType(): MediaType = "application/json".toMediaType()

    override fun contentLength(): Long = -1

    override fun source(): BufferedSource {
      return object : Source {
          private var written = -1L

          override fun read(
            sink: Buffer,
            byteCount: Long,
          ): Long {
            val part =
              when {
                written == -1L -> start
                written < files -> file
                written == files -> end
                else -> return -1
              }
            written++
            sink.writeUtf8(part)
            return part.length.toLong()
          }

          override fun timeout(): Timeout = Timeout.NONE

          override fun close() {}
        }
        .buffer()
    }
  }
}
