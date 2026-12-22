package voice.core.audiobookshelf.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.runner.RunWith
import retrofit2.HttpException
import retrofit2.Response
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.Preferences
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.api.AbsBookmark
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AbsUser
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.api.ListeningSessionsResponse
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.bookId
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.freeBook
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.serverBook
import voice.core.data.BookId
import voice.core.data.ServerListeningSession
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ListeningStatsRepo
import voice.core.data.store.CurrentBookStore

@RunWith(AndroidJUnit4::class)
class AudiobookshelfSyncTest {

  private val account =
    Account(
      serverUrl = "https://abs.example.com/",
      userId = "user",
      username = "paul",
      accessToken = "access",
      refreshToken = "refresh",
      libraryIds = listOf("library"),
      serverVersion = "2.37.1",
    )
  private val firstProgress = listOf(AbsMediaProgress(libraryItemId = "item", currentTime = 80.0))
  private val secondProgress = listOf(AbsMediaProgress(libraryItemId = "item", currentTime = 90.0))
  private val bookmarks = listOf(AbsBookmark(libraryItemId = "item", time = 5.0))

  private val api =
    mockk<AudiobookshelfApi> {
      coEvery { listeningSessions(any(), any()) } returns ListeningSessionsResponse(emptyList(), 0)
      coEvery { me() } returnsMany
        listOf(
          AbsUser(id = "user", username = "paul", mediaProgress = firstProgress),
          AbsUser(
            id = "user",
            username = "paul",
            mediaProgress = secondProgress,
            bookmarks = bookmarks,
          ),
        )
    }
  private val librarySync = mockk<LibrarySync>(relaxUnitFun = true)
  private val progressSync =
    mockk<ProgressSync>(relaxUnitFun = true) {
      every { beginRead() } returns 0L
    }
  private val bookmarkSync = mockk<BookmarkSync>(relaxUnitFun = true)

  private val stats = mockk<ListeningStatsRepo>(relaxUnitFun = true)
  private val preferences = PreferencesStore(MemoryDataStore(Preferences(deviceId = "phone")))
  private val context = mockk<Context>()
  private val accountStore = AccountStore(MemoryDataStore<Account?>(account))
  private val books =
    mockk<BookRepository>(relaxUnitFun = true) {
      coEvery { all() } returns emptyList()
      every { flow() } returns flowOf(emptyList())
    }
  private val current = CurrentBookStore(MemoryDataStore<BookId?>(null))
  private val contents = mockk<BookContentRepo> { coEvery { all() } returns emptyList() }
  private val sync =
    AudiobookshelfSync(
      accountStore = accountStore,
      http = mockk<AudiobookshelfHttp> { every { authenticatedApi(any()) } returns api },
      librarySync = librarySync,
      progressSync = progressSync,
      bookmarkSync = bookmarkSync,
      downloads = mockk<AudiobookshelfDownloads>(relaxUnitFun = true),
      listeningSessionReporter = mockk(relaxUnitFun = true),
      listeningSessionSync = ListeningSessionSync(preferences, stats),
      bookRepository = books,
      contentRepo = contents,
      currentBookStore = current,
      playStateManager = mockk(),
      context = context,
    )

  @Test
  fun `a restored library hides books without a matching owner and clears the old selection`() =
    runTest {
      val mine = serverBook(account = account).content
      val other = serverBook(account = account.copy(userId = "other")).content
      val legacy = mine.copy(id = BookId("abs://item/dune"))
      coEvery { contents.all() } returns listOf(mine, other, legacy, freeBook().content)
      current.updateData { legacy.id }

      sync.hideOtherAccounts(account)

      assertEquals(null, current.data.first())
      coVerify { books.updateBooks(setOf(other.id, legacy.id), any()) }
    }

  @Test
  fun `a server response for a different listener cannot start a sync`() = runTest {
    coEvery { api.me() } returns AbsUser("other", "other", mediaProgress = firstProgress)
    sync.syncNow(account)
    coVerify(exactly = 0) { progressSync.syncAll(any(), any(), any(), any()) }
    coVerify(exactly = 0) { librarySync.sync(any()) }
  }

  @Test
  fun `the initial sync runs when Android refuses to let Voice watch the network`() = runTest {
    val connectivityManager =
      mockk<ConnectivityManager> {
        every { registerDefaultNetworkCallback(any()) } throws SecurityException()
      }
    every { context.getSystemService(ConnectivityManager::class.java) } returns connectivityManager

    try {
      sync.start()
      coVerify(exactly = 1, timeout = 5_000) { librarySync.sync(account) }
    } finally {
      sync.cancel()
    }
  }

  @Test
  fun `a validated network triggers another sync after startup`() = runBlocking {
    val callback = slot<ConnectivityManager.NetworkCallback>()
    val connectivityManager =
      mockk<ConnectivityManager> {
        every { registerDefaultNetworkCallback(capture(callback)) } returns Unit
      }
    every { context.getSystemService(ConnectivityManager::class.java) } returns connectivityManager
    val capabilities =
      mockk<NetworkCapabilities> {
        every { hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) } returns true
      }

    try {
      sync.start()
      coVerify(exactly = 1, timeout = 5_000) { librarySync.sync(account) }
      withTimeout(5_000) { sync.syncing.first { !it } }

      callback.captured.onCapabilitiesChanged(mockk<Network>(), capabilities)
      coVerify(exactly = 2, timeout = 5_000) { librarySync.sync(account) }
    } finally {
      sync.cancel()
    }
  }

  @Test
  fun `the place of another device is there before the library is done`() = runTest {
    sync.syncNow(account)

    coVerifyOrder {
      progressSync.syncAll(account, firstProgress, 0L, beforeLibrary = true)
      librarySync.sync(account)
    }
  }

  @Test
  fun `a book the sync just fetched takes its place over after the library`() = runTest {
    sync.syncNow(account)

    coVerifyOrder {
      librarySync.sync(account)
      progressSync.syncAll(account, secondProgress, 0L, beforeLibrary = false)
      bookmarkSync.sync(account, bookmarks, emptyList())
    }
  }

  @Test
  fun `a response without bookmarks leaves local notes alone`() = runTest {
    coEvery { api.me() } returns
      audiobookshelfJson.decodeFromString<AbsUser>("""{"id":"user","username":"paul"}""")

    sync.syncNow(account)

    coVerify(exactly = 0) { bookmarkSync.sync(any(), any(), any()) }
  }

  @Test
  fun `an explicit empty bookmark list can confirm a deletion`() = runTest {
    coEvery { api.me() } returns
      audiobookshelfJson.decodeFromString<AbsUser>(
        """{"id":"user","username":"paul","bookmarks":[]}""",
      )

    sync.syncNow(account)

    coVerify(exactly = 1) { bookmarkSync.sync(account, emptyList(), emptyList()) }
  }

  @Test
  fun `when the library fails, the places still go both ways`() = runTest {
    coEvery { librarySync.sync(account) } throws
      HttpException(Response.error<Unit>(500, "".toResponseBody()))

    sync.syncNow(account)

    coVerify { progressSync.syncAll(account, firstProgress, 0L, beforeLibrary = true) }
    coVerify { progressSync.syncAll(account, secondProgress, 0L, beforeLibrary = false) }
  }

  @Test
  fun `a server that can't be reached syncs nothing`() = runTest {
    coEvery { api.me() } throws IOException()

    sync.syncNow(account)

    assertEquals(ServerReachability.Unreachable, sync.reachability.value)
    coVerify(exactly = 0) { progressSync.syncAll(any(), any(), any(), any()) }
    coVerify(exactly = 0) { librarySync.sync(any()) }
  }

  @Test
  fun `a full sync imports book listening from all pages except this device`() = runTest {
    coEvery { api.listeningSessions(page = 0, itemsPerPage = any()) } returns
      audiobookshelfJson.decodeFromString<ListeningSessionsResponse>(
        """
          {"numPages":2,"sessions":[
            {"id":"a","libraryItemId":"item","mediaType":"book","displayTitle":"First","deviceInfo":{"id":"other","deviceId":"phone"},"startedAt":100,"timeListening":10},
            {"id":"b","libraryItemId":"pod","mediaType":"podcast","episodeId":"episode","displayTitle":"Episode","startedAt":100,"timeListening":20}
          ]}
        """,
      )
    coEvery { api.listeningSessions(page = 1, itemsPerPage = any()) } returns
      audiobookshelfJson.decodeFromString<ListeningSessionsResponse>(
        """
          {"numPages":2,"sessions":[
            {"id":"c","libraryItemId":"outside","mediaType":"book","displayTitle":"Second","deviceInfo":{"id":"phone","deviceId":"tablet"},"startedAt":200,"timeListening":30.25},
            {"id":"d","libraryItemId":null,"bookId":"older","mediaType":"book","displayTitle":"Third","deviceInfo":null,"startedAt":50,"timeListening":15}
          ]}
        """,
      )

    sync.syncNow(account)

    val source = slot<String>()
    val sessions = slot<List<ServerListeningSession>>()
    coVerify { stats.saveServerSessions(capture(source), capture(sessions)) }
    assertEquals(
      listOf(
        ServerListeningSession(
          source.captured,
          "c",
          account.bookId("outside"),
          "Second",
          200,
          30250,
          null,
        ),
        ServerListeningSession(
          source.captured,
          "d",
          account.bookId("book:older"),
          "Third",
          50,
          15000,
          null,
        ),
      ),
      sessions.captured,
    )
  }

  @Test
  fun `each server request captures its own revision before reading`() = runTest {
    every { progressSync.beginRead() } returnsMany listOf(10L, 15L)
    sync.syncNow(account)

    coVerifyOrder {
      val _ = progressSync.beginRead()
      val _ = api.me()
      progressSync.syncAll(account, firstProgress, 10L, beforeLibrary = true)
      val _ = progressSync.beginRead()
      val _ = api.me()
      progressSync.syncAll(account, secondProgress, 15L, beforeLibrary = false)
    }
  }

  @Test
  fun `server finishes arrive even when all listening was local`() = runTest {
    coEvery { api.me() } returns
      audiobookshelfJson.decodeFromString<AbsUser>(
        """
        {"id":"user","username":"paul","mediaProgress":[
          {"libraryItemId":"item","isFinished":true,"finishedAt":700,"lastUpdate":800},
          {"libraryItemId":"pod","episodeId":"one","isFinished":true,"finishedAt":200},
          {"libraryItemId":"other","isFinished":false,"finishedAt":500}
        ]}
      """,
      )

    sync.syncNow(account)

    val sessions = slot<List<ServerListeningSession>>()
    coVerify { stats.saveServerSessions(any(), capture(sessions)) }
    val finish = sessions.captured.single()
    assertEquals("finish:item", finish.sessionId)
    assertEquals(account.bookId("item"), finish.bookId)
    assertEquals(700L, finish.finishedAtMillis)
    assertEquals(0L, finish.listenedMillis)
  }

  @Test
  fun `listening history belongs to one server and user across logins`() = runTest {
    for (login in
      listOf(
        account,
        account.copy(accessToken = "new"),
        account.copy(userId = "another"),
        account.copy(serverUrl = "https://another.example.com/"),
      )) {
      accountStore.updateData { login }
      coEvery { api.me() } returns AbsUser(login.userId, login.username)
      sync.syncNow(login)
    }

    val sources = mutableListOf<String>()
    coVerify { stats.saveServerSessions(capture(sources), any()) }
    assertEquals(3, sources.distinct().size)
    assertEquals(sources[0], sources[1])
  }

  @Test
  fun `a failed history page leaves the previous history and reachability intact`() = runTest {
    coEvery { api.listeningSessions(0, any()) } returns ListeningSessionsResponse(emptyList(), 2)
    coEvery { api.listeningSessions(1, any()) } throws IOException()

    sync.syncNow(account)

    assertEquals(ServerReachability.Reachable, sync.reachability.value)
    coVerify(exactly = 0) { stats.saveServerSessions(any(), any()) }
  }

  @Test
  fun `invalid listening times cannot extend the chart`() = runTest {
    coEvery { api.listeningSessions(0, any()) } returns
      audiobookshelfJson.decodeFromString<ListeningSessionsResponse>(
        """
          {"numPages":1,"sessions":[
            {"id":"a","libraryItemId":"item","mediaType":"book","displayTitle":"First","startedAt":-1,"timeListening":10},
            {"id":"b","libraryItemId":"item","mediaType":"book","displayTitle":"First","startedAt":9223372036854775807,"timeListening":10},
            {"id":"c","libraryItemId":"item","mediaType":"book","displayTitle":"First","startedAt":100,"timeListening":1e30}
          ]}
        """,
      )

    sync.syncNow(account)

    coVerify { stats.saveServerSessions(any(), emptyList()) }
  }
}
