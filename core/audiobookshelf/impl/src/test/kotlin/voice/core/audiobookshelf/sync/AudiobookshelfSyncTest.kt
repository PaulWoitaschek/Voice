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
import io.mockk.verify
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.runner.RunWith
import retrofit2.HttpException
import retrofit2.Response
import voice.core.audiobookshelf.AudiobookshelfIds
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
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.data.ServerListeningSession
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ListeningStatsRepo
import voice.core.playback.PlayerController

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
  private val downloads = mockk<AudiobookshelfDownloads>(relaxUnitFun = true)
  private val player = mockk<PlayerController>(relaxUnitFun = true)
  private val progressSync = mockk<ProgressSync>(relaxUnitFun = true)
  private val bookmarkSync = mockk<BookmarkSync>(relaxUnitFun = true)

  private val stats = mockk<ListeningStatsRepo>(relaxUnitFun = true)
  private val preferences = PreferencesStore(MemoryDataStore(Preferences(deviceId = "phone")))
  private val context = mockk<Context>()
  private val accountStore = mockk<AccountStore> { every { data } returns flowOf(account) }
  private val sync =
    AudiobookshelfSync(
      accountStore = accountStore,
      http = mockk<AudiobookshelfHttp> { every { authenticatedApi(any()) } returns api },
      librarySync = librarySync,
      progressSync = progressSync,
      bookmarkSync = bookmarkSync,
      downloads = downloads,
      playerController = player,
      listeningSessionReporter = mockk(relaxUnitFun = true),
      listeningSessionSync = ListeningSessionSync(preferences, stats),
      bookRepository =
        mockk<BookRepository> {
          coEvery { all() } returns emptyList()
          every { flow() } returns flowOf(emptyList())
        },
      contentRepo = mockk(),
      playStateManager = mockk(),
      context = context,
    )

  @Test
  fun `replaced files update only this book's downloads`() = runTest {
    val id = AudiobookshelfIds.bookId("item")
    coEvery { librarySync.refreshBook(id) } returns BookChange.Files

    sync.refreshBook(id).join()

    coVerify { downloads.reconcile(id) }
    verify { player.refreshSeries(id) }
    coVerify(exactly = 0) { librarySync.sync(any()) }
  }

  @Test
  fun `a chapter edit updates the loaded player without replacing downloads`() = runTest {
    val id = AudiobookshelfIds.bookId("item")
    coEvery { librarySync.refreshBook(id) } returns BookChange.Details

    sync.refreshBook(id).join()

    verify { player.refreshSeries(id) }
    coVerify(exactly = 0) { downloads.reconcile(any()) }
  }

  @Test
  fun `opening offline refreshes the player from the last library sync`() = runTest {
    val id = AudiobookshelfIds.bookId("item")
    coEvery { librarySync.refreshBook(id) } returns null

    sync.refreshBook(id).join()

    verify { player.refreshSeries(id) }
    coVerify(exactly = 0) { downloads.reconcile(any()) }
  }

  @Test
  fun `signing out cancels the request for the open book`() = runTest {
    val id = AudiobookshelfIds.bookId("item")
    coEvery { librarySync.refreshBook(id) } coAnswers { awaitCancellation() }

    val request = sync.refreshBook(id)
    coVerify(timeout = 5_000) {
      val _ = librarySync.refreshBook(id)
    }
    sync.cancel()

    assertTrue(request.isCancelled)
    verify(exactly = 0) { player.refreshSeries(any()) }
    coVerify(exactly = 0) { downloads.reconcile(any()) }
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
      progressSync.syncAll(account, firstProgress, beforeLibrary = true)
      librarySync.sync(account)
    }
  }

  @Test
  fun `a book the sync just fetched takes its place over after the library`() = runTest {
    sync.syncNow(account)

    coVerifyOrder {
      librarySync.sync(account)
      progressSync.syncAll(account, secondProgress, beforeLibrary = false)
      bookmarkSync.sync(account, bookmarks, emptyList())
    }
  }

  @Test
  fun `when the library fails, the places still go both ways`() = runTest {
    coEvery { librarySync.sync(account) } throws
      HttpException(Response.error<Unit>(500, "".toResponseBody()))

    sync.syncNow(account)

    coVerify { progressSync.syncAll(account, firstProgress, beforeLibrary = true) }
    coVerify { progressSync.syncAll(account, secondProgress, beforeLibrary = false) }
  }

  @Test
  fun `a server that can't be reached syncs nothing`() = runTest {
    coEvery { api.me() } throws IOException()

    sync.syncNow(account)

    assertEquals(ServerReachability.Unreachable, sync.reachability.value)
    coVerify(exactly = 0) { progressSync.syncAll(any(), any(), any()) }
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
          AudiobookshelfIds.bookId("outside"),
          "Second",
          200,
          30250,
          null,
        ),
        ServerListeningSession(
          source.captured,
          "d",
          AudiobookshelfIds.bookId("book:older"),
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
    assertEquals(AudiobookshelfIds.bookId("item"), finish.bookId)
    assertEquals(700L, finish.finishedAtMillis)
    assertEquals(0L, finish.listenedMillis)
  }

  @Test
  fun `listening history belongs to one server and user across logins`() = runTest {
    sync.syncNow(account)
    sync.syncNow(account.copy(accessToken = "new"))
    sync.syncNow(account.copy(userId = "another"))
    sync.syncNow(account.copy(serverUrl = "https://another.example.com/"))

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
