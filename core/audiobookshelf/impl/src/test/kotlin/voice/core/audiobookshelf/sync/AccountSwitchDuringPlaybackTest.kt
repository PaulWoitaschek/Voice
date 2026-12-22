package voice.core.audiobookshelf.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.runner.RunWith
import retrofit2.Response
import voice.core.audiobookshelf.MemoryBookRepository
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.Preferences
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.api.PlaybackSessionResponse
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.serverBook
import voice.core.audiobookshelf.testAccount
import voice.core.data.store.CurrentBookStore
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerController
import voice.core.playback.RemoteProgressImpl
import voice.core.playback.playstate.PlayStateManager

@RunWith(AndroidJUnit4::class)
class AccountSwitchDuringPlaybackTest {
  private val accounts = AccountStore(MemoryDataStore(testAccount))
  private val other = testAccount.copy(userId = "other")
  private val api =
    mockk<AudiobookshelfApi> {
      coEvery { updateProgress(any(), any()) } returns Response.success(Unit)
      coEvery { startSession(any(), any()) } returns PlaybackSessionResponse("session")
      coEvery { closeSession(any(), any()) } returns Response.success(Unit)
    }
  private val http = mockk<AudiobookshelfHttp> { every { authenticatedApi(any()) } returns api }
  private val book = serverBook("item")
  private val repo = MemoryBookRepository(book)
  private val synced = SyncedProgressStore(MemoryDataStore(emptyMap()))
  private val playState =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val states = PlayStateManager(playState)
  private val player = mockk<PlayerController> { coEvery { livePlaybackState(any()) } returns null }
  private val progress =
    ProgressSync(
      http,
      repo,
      synced,
      states,
      player,
      RemoteProgressImpl(
        repo,
        PlaybackCoordinator(states),
        mockk {
          coEvery { applyIfLoaded(any()) } returns null
        },
        LastPlaybackSpeedStore(MemoryDataStore(1F)),
      ),
      accounts,
    )

  @Test
  fun `a response after sign out cannot move the book or confirm its place`() = runTest {
    coEvery { api.progress("item") } coAnswers
      {
        accounts.updateData { null }
        Response.success(AbsMediaProgress(currentTime = 40.0))
      }

    progress.pull(testAccount, book.id)

    assertEquals(0, repo.get(book.id)!!.position)
    assertTrue(synced.data.first().isEmpty())
  }

  @Test
  fun `a response from the previous login of the same listener cannot change the book`() = runTest {
    coEvery { api.progress("item") } coAnswers
      {
        accounts.updateData { testAccount.copy(loginId = Uuid.random()) }
        Response.success(AbsMediaProgress(currentTime = 40.0))
      }

    progress.pull(testAccount, book.id)

    assertEquals(0, repo.get(book.id)!!.position)
    assertTrue(synced.data.first().isEmpty())
  }

  @Test
  fun `a late refresh cannot send a newer local position to the next listener`() = runTest {
    repo.updateBook(book.id) {
      it.copy(positionInChapter = 30_000, lastPlayedAt = Instant.fromEpochMilliseconds(9_000))
    }
    coEvery { api.progress("item") } coAnswers
      {
        accounts.updateData { other }
        Response.success(AbsMediaProgress(currentTime = 5.0, lastUpdate = 5_000))
      }

    progress.pull(testAccount, book.id)

    coVerify(exactly = 0) {
      val _ = api.updateProgress(any(), any())
    }
    assertTrue(synced.data.first().isEmpty())
  }

  @Test
  fun `the next listener cannot refresh or upload a book from the last account`() = runTest {
    repo.updateBook(book.id) { it.copy(positionInChapter = 30_000) }
    accounts.updateData { other }

    progress.pull(other, book.id)
    val _ = progress.push(other, book.id)
    progress.syncAll(other, emptyList())

    coVerify(exactly = 0) {
      val _ = api.progress(any())
    }
    coVerify(exactly = 0) {
      val _ = api.updateProgress(any(), any())
    }
    assertTrue(synced.data.first().isEmpty())
  }

  @Test
  fun `an upload that ends after sign out cannot confirm a position`() = runTest {
    repo.updateBook(book.id) { it.copy(positionInChapter = 30_000) }
    coEvery { api.updateProgress(any(), any()) } coAnswers
      {
        accounts.updateData { null }
        Response.success(Unit)
      }

    val _ = progress.push(testAccount, book.id)

    assertTrue(synced.data.first().isEmpty())
  }

  @Test
  fun `a late failed pause report cannot send a fallback position to the next listener`() =
    runTest {
      coEvery { api.syncSession(any(), any()) } coAnswers
        {
          accounts.updateData { other }
          Response.error(404, "".toResponseBody())
        }

      playAndPause()

      coVerify(exactly = 1) {
        val _ = api.syncSession("session", any())
      }
      coVerify(exactly = 0) {
        val _ = api.updateProgress(any(), any())
      }
      assertTrue(synced.data.first().isEmpty())
    }

  @Test
  fun `a token refresh keeps the session and confirms the pause position`() = runTest {
    coEvery { api.syncSession(any(), any()) } coAnswers
      {
        accounts.updateData { it?.copy(accessToken = "refreshed") }
        Response.success(Unit)
      }

    playAndPause()
    advanceTimeBy(601_000)

    coVerify(exactly = 1) {
      val _ = api.closeSession("session", any())
    }
    assertEquals(30_000, synced.data.first().getValue(book.id.value).positionMs)
  }

  @Test
  fun `a late pause report cannot confirm or close a session under a new login`() = runTest {
    coEvery { api.syncSession(any(), any()) } coAnswers
      {
        accounts.updateData { other }
        Response.success(Unit)
      }

    playAndPause()
    advanceTimeBy(601_000)

    coVerify(exactly = 1) {
      val _ = api.syncSession("session", any())
    }
    coVerify(exactly = 0) {
      val _ = api.closeSession(any(), any())
    }
    assertTrue(synced.data.first().isEmpty())
  }

  private suspend fun TestScope.playAndPause() {
    repo.updateBook(book.id) { it.copy(positionInChapter = 30_000) }
    playState.value = PlayStateManager.PlayState.Playing(book.id)
    ListeningSessionReporter(
        http,
        accounts,
        PreferencesStore(MemoryDataStore(Preferences(deviceId = "local"))),
        CurrentBookStore(MemoryDataStore(book.id)),
        repo,
        states,
        progress,
        mockk { every { versionName } returns "test" },
        player,
      )
      .start(backgroundScope)
    runCurrent()
    playState.value = PlayStateManager.PlayState.Paused
    advanceTimeBy(501)
  }
}
