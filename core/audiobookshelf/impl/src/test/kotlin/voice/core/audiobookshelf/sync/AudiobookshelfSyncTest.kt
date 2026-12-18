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
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.api.AbsBookmark
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AbsUser
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.data.repo.BookRepository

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
  private val progressSync = mockk<ProgressSync>(relaxUnitFun = true)
  private val bookmarkSync = mockk<BookmarkSync>(relaxUnitFun = true)

  private val context = mockk<Context>()
  private val accountStore = mockk<AccountStore> { every { data } returns flowOf(account) }
  private val sync =
    AudiobookshelfSync(
      accountStore = accountStore,
      http = mockk<AudiobookshelfHttp> { every { authenticatedApi(any()) } returns api },
      librarySync = librarySync,
      progressSync = progressSync,
      bookmarkSync = bookmarkSync,
      downloads = mockk<AudiobookshelfDownloads>(relaxUnitFun = true),
      listeningSessionReporter = mockk(relaxUnitFun = true),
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
}
