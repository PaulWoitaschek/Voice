package voice.core.audiobookshelf.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.testAccount
import voice.core.settings.impl.AudiobookshelfStoresModule

@RunWith(AndroidJUnit4::class)
class AccountStoreTest {
  @Test
  fun `an older account file keeps the login until sign-out`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val file = context.filesDir.resolve("audiobookshelf/account.json")
    val _ = file.parentFile!!.mkdirs()
    file.writeText(
      """
      {
        "serverUrl": "https://audiobooks.example.com/",
        "userId": "user",
        "username": "paul",
        "accessToken": "access",
        "refreshToken": "refresh",
        "libraryIds": ["library"],
        "serverVersion": "2.37.1",
        "unknownField": true
      }
      """
        .trimIndent(),
    )

    val store = AudiobookshelfStoresModule.account(context)
    assertEquals(testAccount, store.activeLogin.first())
    val _ = store.updateData { null }
    assertEquals("null", file.readText())
  }

  @Test
  fun `a token refresh keeps the login when the store reads the account from disk`() = runTest {
    MockWebServer().use { server ->
      server.start()
      val store = AudiobookshelfStoresModule.account(ApplicationProvider.getApplicationContext())
      val account = testAccount.copy(serverUrl = server.url("/").toString())
      store.updateData { account }
      val api = AudiobookshelfHttp(store, OkHttpClient()).authenticatedApi(account)
      server.enqueue(MockResponse(code = 401))
      server.enqueue(
        MockResponse(
          body =
            """{"user":{"id":"user","username":"paul","accessToken":"new","refreshToken":"next"}}""",
        ),
      )
      server.enqueue(MockResponse(code = 204))

      assertEquals(204, api.progress("book").code())
      assertEquals(account.copy(accessToken = "new", refreshToken = "next"), store.data.first())
    }
  }
}
