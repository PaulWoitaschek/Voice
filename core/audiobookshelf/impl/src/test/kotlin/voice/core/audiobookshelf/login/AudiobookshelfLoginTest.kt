package voice.core.audiobookshelf.login

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.FindServerResult
import voice.core.audiobookshelf.LoginResult
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.AudiobookshelfAccount
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.http.AudiobookshelfHttp

class AudiobookshelfLoginTest {

  private val server = MockWebServer()

  @Before
  fun setUp() {
    server.start()
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `a server is found and signed in to`() = runTest {
    server.enqueue(
      MockResponse(
        code = 200,
        body =
          """{"app":"audiobookshelf","serverVersion":"2.37.1","isInit":true,"authMethods":["local"]}""",
      ),
    )
    server.enqueue(
      MockResponse(
        code = 200,
        body = """{"user":{"id":"1","username":"paul","accessToken":"a","refreshToken":"r"}}""",
      ),
    )
    val serverLogin = serverLogin()

    val found = assertIs<FindServerResult.Found>(serverLogin.findServer(server.url("/").toString()))
    val login = serverLogin.login(found.server, "paul", "voice")

    assertIs<LoginResult.Success>(login)
    val requests = List(2) { server.takeRequest() }
    assertEquals("true", requests.last().headers["x-return-tokens"])
  }

  @Test
  fun `a page in front of the server doesn't break the login`() = runTest {
    server.enqueue(
      MockResponse(
        code = 200,
        body =
          """{"app":"audiobookshelf","serverVersion":"2.37.1","isInit":true,"authMethods":["local"]}""",
      ),
    )
    server.enqueue(MockResponse(code = 200, body = "<html>Sign in to the proxy</html>"))
    val serverLogin = serverLogin()

    val found = assertIs<FindServerResult.Found>(serverLogin.findServer(server.url("/").toString()))

    assertEquals(LoginResult.Failed, serverLogin.login(found.server, "paul", "voice"))
  }

  @Test
  fun `a server that is too old is turned down`() = runTest {
    server.enqueue(
      MockResponse(
        code = 200,
        body =
          """{"app":"audiobookshelf","serverVersion":"2.20.0","isInit":true,"authMethods":["local"]}""",
      ),
    )

    assertEquals(
      FindServerResult.TooOld("2.20.0"),
      serverLogin().findServer(server.url("/").toString()),
    )
  }

  @Test
  fun `a server that redirects is stored where the redirect ends`() = runTest {
    server.enqueue(
      MockResponse(code = 308, headers = Headers.headersOf("Location", "/audiobookshelf/status")),
    )
    server.enqueue(
      MockResponse(
        code = 200,
        body =
          """{"app":"audiobookshelf","serverVersion":"2.37.1","isInit":true,"authMethods":["local"]}""",
      ),
    )

    val found =
      assertIs<FindServerResult.Found>(serverLogin().findServer(server.url("/").toString()))

    assertEquals(server.url("/audiobookshelf/").toString(), found.server.url)
  }

  @Test
  fun `reading a saved account keeps its login across updates`() {
    val first = account()
    val saved = audiobookshelfJson.encodeToString(first)
    val restored = audiobookshelfJson.decodeFromString<Account>(saved)

    assertFalse(saved.contains("ownerKey"))
    assertTrue(first.sameOwner(restored))
    assertTrue(first.sameLogin(restored))
  }

  @Test
  fun `the same user id on another server cannot renew the login`() = runTest {
    val first = account()
    val store = MemoryDataStore<Account?>(first)
    val login = serverLogin(store)
    val second = first.copy(serverUrl = server.url("/other/").toString())

    assertFalse(login.renewLogin(AccountLogin(second, first.loginId)))
    assertEquals(first, store.data.first())
  }

  @Test
  fun `renewing after sign out keeps the listener signed out`() = runTest {
    val store = MemoryDataStore<Account?>(null)

    assertFalse(serverLogin(store).renewLogin(AccountLogin(account(), account().loginId)))
    assertNull(store.data.first())
  }

  @Test
  fun `a pending login cannot replace a newer login of the same listener`() = runTest {
    val pending = AccountLogin(account(), account().loginId)
    val current = account()
    val store = MemoryDataStore<Account?>(current)
    val login = serverLogin(store)

    assertFalse(login.renewLogin(pending))
    login.connect(pending, listOf("other"))
    assertEquals(current, store.data.first())
  }

  @Test
  fun `connecting the same user id on another server signs out the first account`() = runTest {
    val first = account()
    val store = MemoryDataStore<Account?>(first)
    val serverAccount = serverAccount(store)
    val login = serverLogin(store, serverAccount)
    val second = first.copy(serverUrl = server.url("/other/").toString())

    login.connect(AccountLogin(second, first.loginId), listOf("library"))

    coVerify { serverAccount.signOut(first) }
    assertEquals(second, store.data.first())
  }

  private fun account() =
    Account(
      serverUrl = server.url("/").toString(),
      userId = "1",
      loginId = Uuid.random(),
      username = "paul",
      accessToken = "old",
      refreshToken = "old",
      libraryIds = listOf("library"),
      serverVersion = "2.37.1",
    )

  @Test
  fun `signing in again with another account keeps the one that is there`() = runTest {
    server.enqueue(
      MockResponse(
        code = 200,
        body =
          """{"app":"audiobookshelf","serverVersion":"2.37.1","isInit":true,"authMethods":["local"]}""",
      ),
    )
    server.enqueue(
      MockResponse(
        code = 200,
        body = """{"user":{"id":"2","username":"kim","accessToken":"a","refreshToken":"r"}}""",
      ),
    )
    val stored = account()
    val accountStore = MemoryDataStore<Account?>(stored)
    val serverLogin = serverLogin(accountStore)

    val found = assertIs<FindServerResult.Found>(serverLogin.findServer(server.url("/").toString()))
    val login = assertIs<LoginResult.Success>(serverLogin.login(found.server, "kim", "voice"))

    assertFalse(serverLogin.renewLogin(login.login))
    assertEquals(stored, accountStore.data.first())
  }

  @Test
  fun `signing in again keeps the libraries and their names`() = runTest {
    server.enqueue(
      MockResponse(
        code = 200,
        body =
          """{"app":"audiobookshelf","serverVersion":"2.37.1","isInit":true,"authMethods":["local"]}""",
      ),
    )
    server.enqueue(
      MockResponse(
        code = 200,
        body = """{"user":{"id":"1","username":"paul","accessToken":"a","refreshToken":"r"}}""",
      ),
    )
    val stored = account().copy(libraryNames = mapOf("library" to "Kids"), needsLogin = true)
    val accountStore = MemoryDataStore<Account?>(stored)
    val serverAccount = mockk<AudiobookshelfAccount>(relaxUnitFun = true)
    val serverLogin = serverLogin(accountStore, serverAccount)

    val found = assertIs<FindServerResult.Found>(serverLogin.findServer(server.url("/").toString()))
    val login = assertIs<LoginResult.Success>(serverLogin.login(found.server, "paul", "voice"))

    assertTrue(serverLogin.renewLogin(login.login))
    coVerify { serverAccount.stopPlaybackAndSync() }
    val renewed = accountStore.data.first()!!
    assertNotEquals(stored.loginId, renewed.loginId)
    assertEquals(
      expected =
        stored.copy(
          accessToken = "a",
          refreshToken = "r",
          needsLogin = false,
          loginId = renewed.loginId,
        ),
      actual = renewed,
    )
  }

  @Test
  fun `connecting another account signs out the one that is there`() = runTest {
    server.enqueue(
      MockResponse(
        code = 200,
        body =
          """{"app":"audiobookshelf","serverVersion":"2.37.1","isInit":true,"authMethods":["local"]}""",
      ),
    )
    server.enqueue(
      MockResponse(
        code = 200,
        body = """{"user":{"id":"2","username":"kim","accessToken":"a","refreshToken":"r"}}""",
      ),
    )
    val accountStore = MemoryDataStore<Account?>(account())
    val serverAccount = serverAccount(accountStore)
    val serverLogin = serverLogin(accountStore, serverAccount)

    val found = assertIs<FindServerResult.Found>(serverLogin.findServer(server.url("/").toString()))
    val login = assertIs<LoginResult.Success>(serverLogin.login(found.server, "kim", "voice"))
    serverLogin.connect(login.login, listOf("library"))

    coVerify { serverAccount.signOut(any()) }
    assertEquals("2", accountStore.data.first()?.userId)
  }

  private fun serverAccount(store: MemoryDataStore<Account?>): AudiobookshelfAccount = mockk {
    coEvery { signOut(any()) } coAnswers
      {
        val _ = store.updateData { null }
      }
  }

  private fun serverLogin(
    accountStore: MemoryDataStore<Account?> = MemoryDataStore(null),
    serverAccount: AudiobookshelfAccount = mockk(),
  ): AudiobookshelfLogin {
    val store = AccountStore(accountStore)
    val http = AudiobookshelfHttp(store, OkHttpClient())
    return AudiobookshelfLogin(
      serverFinder = ServerFinder(http),
      previews = LibrariesPreviews(http, context = mockk()),
      serverAccount = serverAccount,
      accountStore = store,
      http = http,
      sync = mockk(relaxed = true),
      analytics = mockk(relaxed = true),
    )
  }
}
