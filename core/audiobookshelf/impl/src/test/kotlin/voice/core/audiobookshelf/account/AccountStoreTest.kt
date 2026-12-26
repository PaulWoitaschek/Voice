package voice.core.audiobookshelf.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.testAccount
import voice.core.settings.impl.DataStoreSettingFactory

@RunWith(AndroidJUnit4::class)
class AccountStoreTest {
  private val application = ApplicationProvider.getApplicationContext<Application>()
  private val factory = DataStoreSettingFactory(Json.Default, application)

  @Test
  fun `an existing account file keeps the listener signed in`() = runTest {
    val directory = application.filesDir.resolve("audiobookshelf")
    directory.mkdirs()
    directory
      .resolve("account.json")
      .writeText(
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

    val store = AccountStore(application, factory)

    assertEquals(testAccount, store.activeLogin.first())
  }

  @Test
  fun `a token refresh keeps the login when DataStore reads the account from disk`() = runTest {
    MockWebServer().use { server ->
      server.start()
      val store = AccountStore(application, factory)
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
