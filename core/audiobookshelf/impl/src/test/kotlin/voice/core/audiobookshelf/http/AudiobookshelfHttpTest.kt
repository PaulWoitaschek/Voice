package voice.core.audiobookshelf.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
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
  fun `a response that doesn't fit into memory as text is read`() = runTest {
    // as text, a response is in memory twice: as its bytes and as the string made from them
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

  /** A book as the server sends it, with the many fields Voice doesn't read. */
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
