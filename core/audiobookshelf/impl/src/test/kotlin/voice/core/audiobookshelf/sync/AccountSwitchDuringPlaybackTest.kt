package voice.core.audiobookshelf.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import voice.core.audiobookshelf.api.SessionSyncRequest
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.serverBook
import voice.core.audiobookshelf.testAccount
import voice.core.data.BookCategory
import voice.core.data.store.CurrentBookStore
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.ListeningTime
import voice.core.playback.LoadedProgressResult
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
  private val second = serverBook("second")
  private val selection = CurrentBookStore(MemoryDataStore(book.id)) { true }
  private val repo = MemoryBookRepository(book, second)
  private val synced = spyk(SyncedProgressStore(MemoryDataStore(emptyMap())))
  private val playState =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val states = PlayStateManager(playState)
  private val player =
    mockk<PlayerController>(relaxUnitFun = true) {
      coEvery { livePlaybackState() } returns null
      coEvery { savePositionForSync(any()) } returns true
    }
  private val progress =
    ProgressSync(
      http,
      repo,
      synced,
      states,
      player,
      RemoteProgressImpl(
        repo,
        PlaybackCoordinator(states, mockk(relaxUnitFun = true)),
        mockk {
          coEvery { applyIfLoaded(any()) } returns LoadedProgressResult.NotLoaded
        },
        LastPlaybackSpeedStore(MemoryDataStore(1F)),
      ),
      accounts,
    )

  @Test
  fun `a read that predates a confirmed rewind checks the server again`() = runTest {
    val reply = CompletableDeferred<Response<AbsMediaProgress>>()
    coEvery { api.progress("item") } coAnswers
      {
        reply.await()
      } andThen
      Response.success(AbsMediaProgress(currentTime = 30.0, lastUpdate = 20))
    coEvery { api.syncSession(any(), any()) } returns Response.success(Unit)

    val read = launch { progress.pull(testAccount, book.id) }
    runCurrent()
    playAndPause()
    val confirmed = synced.data.first()[book.id.value]
    reply.complete(Response.success(AbsMediaProgress(currentTime = 40.0, lastUpdate = 10)))
    read.join()

    assertEquals(30_000, confirmed?.positionMs)
    assertEquals(30_000, repo.get(book.id)!!.position)
    assertEquals(20, synced.data.first().getValue(book.id.value).serverLastUpdate)
    coVerify(exactly = 2) {
      val _ = api.progress("item")
    }
  }

  @Test
  fun `a full read checks only the book whose position was confirmed again`() = runTest {
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 30_000) }
    assertTrue(progress.push(testAccount, book.id))
    val beforeRead = progress.beginRead()
    coEvery { api.syncSession(any(), any()) } returns Response.success(Unit)
    coEvery { api.progress("item") } returns
      Response.success(AbsMediaProgress(currentTime = 30.0, lastUpdate = 20))
    playAndPause()

    progress.syncAll(
      testAccount,
      listOf(
        AbsMediaProgress(libraryItemId = "item", currentTime = 40.0, lastUpdate = 10),
        AbsMediaProgress(libraryItemId = "second", currentTime = 50.0, lastUpdate = 15),
      ),
      beforeRead,
      pendingFiles = emptySet(),
    )

    assertEquals(30_000, repo.get(book.id)!!.position)
    assertEquals(50_000, repo.get(second.id)!!.position)
    assertEquals(20, synced.data.first().getValue(book.id.value).serverLastUpdate)
    coVerify(exactly = 1) {
      val _ = api.progress("item")
    }
  }

  @Test
  fun `a server restart during a pause sends the rejected interval to a new session`() = runTest {
    coEvery { api.startSession("item", any()) } returns
      PlaybackSessionResponse("first") andThen
      PlaybackSessionResponse("second")
    coEvery { api.syncSession("first", any()) } returns
      Response.success(Unit) andThen
      Response.error(404, "".toResponseBody())
    coEvery { api.syncSession("second", any()) } returns Response.success(Unit)
    val listening = startReporting()
    listening.start(book.id)
    advanceTimeBy(5_000)
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    advanceTimeBy(360_000)

    playState.value = PlayStateManager.PlayState.Playing(book.id)
    listening.start(book.id)
    advanceTimeBy(15_000)
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 20_000) }
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()

    coVerify(exactly = 1) {
      val _ = api.syncSession("first", match { it.timeListened == 15.0 })
      val _ = api.syncSession("second", match { it.timeListened == 15.0 && it.currentTime == 20.0 })
    }
    coVerify(exactly = 0) {
      val _ = api.updateProgress(any(), any())
    }
    assertEquals(20_000, synced.data.first().getValue(book.id.value).positionMs)
  }

  @Test
  fun `a late upload only confirms the position that it sent`() = runTest {
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 45_000) }
    coEvery { api.updateProgress("item", match { it.currentTime == 45.0 }) } coAnswers
      {
        repo.updateBook(book.id) {
          it.copy(status = BookCategory.CURRENT, positionInChapter = 30_000)
        }
        Response.success(Unit)
      }

    assertTrue(progress.push(testAccount, book.id))
    assertEquals(45_000, synced.data.first().getValue(book.id.value).positionMs)
    assertTrue(progress.push(testAccount, book.id))
    assertEquals(30_000, synced.data.first().getValue(book.id.value).positionMs)

    coVerify(exactly = 1) {
      val _ = api.updateProgress("item", match { it.currentTime == 30.0 })
    }
  }

  @Test
  fun `a seek waits for a pause report and then sends its own position`() = runTest {
    val reply = CompletableDeferred<Unit>()
    coEvery { api.syncSession(any(), any()) } coAnswers
      {
        reply.await()
        Response.success(Unit)
      }

    playAndPause()
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 45_000) }
    val push = async { progress.push(testAccount, book.id) }
    runCurrent()
    val sentBeforeReply = push.isCompleted
    reply.complete(Unit)
    assertTrue(push.await())
    runCurrent()

    assertFalse(sentBeforeReply)
    assertEquals(45_000, synced.data.first().getValue(book.id.value).positionMs)
    coVerify(exactly = 1) {
      val _ = api.updateProgress("item", match { it.currentTime == 45.0 })
    }
  }

  @Test
  fun `a slow upload leaves other books free to send their positions`() = runTest {
    val reply = CompletableDeferred<Unit>()
    coEvery { api.updateProgress("item", any()) } coAnswers
      {
        reply.await()
        Response.success(Unit)
      }
    repo.updateBooks(setOf(book.id, second.id)) {
      it.copy(status = BookCategory.CURRENT, positionInChapter = 30_000)
    }

    val slow = async { progress.push(testAccount, book.id) }
    runCurrent()
    val fast = async { progress.push(testAccount, second.id) }
    runCurrent()
    val confirmed = synced.data.first().keys
    reply.complete(Unit)
    assertTrue(slow.await())
    assertTrue(fast.await())

    assertEquals(setOf(second.id.value), confirmed)
  }

  @Test
  fun `thirty seconds of listening exclude buffering interruptions and seeks`() = runTest {
    val reports = mutableListOf<SessionSyncRequest>()
    coEvery { api.syncSession(any(), capture(reports)) } returns Response.success(Unit)
    val listening = startReporting()
    advanceTimeBy(5_000)
    listening.start(book.id)
    advanceTimeBy(10_000)
    listening.stop()
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 45_000) }
    advanceTimeBy(40_000)
    listening.start(book.id)
    advanceTimeBy(20_000)
    assertTrue(reports.isEmpty())
    runCurrent()
    assertEquals(listOf(30.0), reports.map { it.timeListened })

    advanceTimeBy(2_500)
    listening.stop()
    advanceTimeBy(601_000)
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()
    assertEquals(listOf(30.0, 2.5), reports.map { it.timeListened })
    assertEquals(45.0, reports.last().currentTime)
    advanceTimeBy(600_000)
    coVerify(exactly = 0) {
      val _ = api.closeSession(any(), any())
    }
    runCurrent()
    coVerify(exactly = 1) {
      val _ = api.closeSession("session", any())
    }
  }

  @Test
  fun `a failed local confirmation keeps reporting without repeating listening time`() = runTest {
    val reports = mutableListOf<SessionSyncRequest>()
    coEvery { api.syncSession("session", capture(reports)) } returns Response.success(Unit)
    coEvery { synced.updateData(any()) } throws IOException() andThenAnswer { callOriginal() }
    val listening = startReporting()
    listening.start(book.id)
    advanceTimeBy(30_000)
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 30_000) }
    runCurrent()
    assertTrue(synced.data.first().isEmpty())

    advanceTimeBy(30_000)
    repo.updateBook(book.id) { it.copy(status = BookCategory.FINISHED, positionInChapter = 60_000) }
    runCurrent()

    assertEquals(listOf(30.0, 30.0), reports.map { it.timeListened })
    assertEquals(60_000, synced.data.first().getValue(book.id.value).positionMs)
  }

  @Test
  fun `a new book reports while the previous book waits for its final reply`() = runTest {
    val reply = CompletableDeferred<Unit>()
    coEvery { api.syncSession("session", any()) } coAnswers
      {
        reply.await()
        Response.success(Unit)
      }
    coEvery { api.startSession("second", any()) } returns PlaybackSessionResponse("next")
    coEvery { api.syncSession("next", any()) } returns Response.success(Unit)
    val listening = startReporting()
    listening.start(book.id)
    advanceTimeBy(5_000)
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()
    coVerify(exactly = 1) {
      val _ = api.syncSession("session", match { it.timeListened == 5.0 })
    }

    selection.selectPlaying(second.id)
    playState.value = PlayStateManager.PlayState.Playing(second.id)
    listening.start(second.id)
    advanceTimeBy(30_000)
    runCurrent()

    coVerify(exactly = 1) {
      val _ = api.syncSession("next", match { it.timeListened == 30.0 })
    }
    coVerify(exactly = 0) {
      val _ = api.closeSession(any(), any())
    }
    assertEquals(setOf(second.id.value), synced.data.first().keys)
    reply.complete(Unit)
    runCurrent()

    assertEquals(setOf(book.id.value, second.id.value), synced.data.first().keys)
    coVerify(exactly = 1) {
      val _ = api.closeSession("session", any())
    }
  }

  @Test
  fun `a six minute pause keeps the session open and adds no listening time`() = runTest {
    val reports = mutableListOf<SessionSyncRequest>()
    coEvery { api.syncSession("session", capture(reports)) } returns Response.success(Unit)
    val listening = startReporting()
    listening.start(book.id)
    advanceTimeBy(5_000)
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    advanceTimeBy(360_000)

    playState.value = PlayStateManager.PlayState.Playing(book.id)
    listening.start(book.id)
    advanceTimeBy(10_000)
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()

    assertEquals(listOf(5.0, 10.0), reports.map { it.timeListened })
    coVerify(exactly = 1) {
      val _ = api.startSession("item", any())
    }
    coVerify(exactly = 0) {
      val _ = api.closeSession(any(), any())
    }
  }

  @Test
  fun `a second pause reports the time heard while the first pause waits for a reply`() = runTest {
    val reports = mutableListOf<SessionSyncRequest>()
    val reply = CompletableDeferred<Unit>()
    coEvery { api.syncSession(any(), capture(reports)) } coAnswers
      {
        reply.await()
        Response.success(Unit)
      } andThen
      Response.success(Unit)
    val listening = startReporting()
    listening.start(book.id)
    advanceTimeBy(5_000)
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()
    playState.value = PlayStateManager.PlayState.Playing(book.id)
    listening.start(book.id)
    advanceTimeBy(10_000)
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()
    val beforeReply = reports.map { it.timeListened }
    reply.complete(Unit)
    runCurrent()

    assertEquals(listOf(5.0), beforeReply)
    assertEquals(listOf(5.0, 10.0), reports.map { it.timeListened })
    advanceTimeBy(601_000)
    coVerify(exactly = 1) {
      val _ = api.startSession(any(), any())
      val _ = api.closeSession("session", any())
    }
  }

  @Test
  fun `a pause keeps listening time while a report waits for another upload`() = runTest {
    val reply = CompletableDeferred<Unit>()
    coEvery { api.updateProgress("item", any()) } coAnswers
      {
        reply.await()
        Response.success(Unit)
      }
    coEvery { api.syncSession(any(), any()) } returns Response.success(Unit)
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 30_000) }
    val push = async { progress.push(testAccount, book.id) }
    val listening = startReporting()
    listening.start(book.id)
    advanceTimeBy(32_000)
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()
    reply.complete(Unit)
    assertTrue(push.await())
    runCurrent()

    coVerify(exactly = 1) {
      val _ = api.syncSession("session", match { it.timeListened == 32.0 })
    }
  }

  @Test
  fun `a pause does not repeat listening time sent before the reply arrives`() = runTest {
    val reports = mutableListOf<SessionSyncRequest>()
    coEvery { api.syncSession(any(), capture(reports)) } coAnswers
      {
        awaitCancellation()
      } andThen
      Response.success(Unit)
    val listening = startReporting()
    listening.start(book.id)
    advanceTimeBy(32_000)
    listening.stop()
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()

    assertEquals(listOf(30.0, 2.0), reports.map { it.timeListened })
  }

  @Test
  fun `a pause sends the final position as soon as the save completes`() = runTest {
    coEvery { api.syncSession(any(), any()) } returns Response.success(Unit)
    coEvery { player.savePositionForSync(book.id) } coAnswers
      {
        repo.updateBook(book.id) {
          it.copy(status = BookCategory.CURRENT, positionInChapter = 37_000)
        }
        true
      }
    playAndPause()

    assertEquals(37_000, synced.data.first().getValue(book.id.value).positionMs)
  }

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
      it.copy(
        status = BookCategory.CURRENT,
        positionInChapter = 30_000,
        lastPlayedAt = Instant.fromEpochMilliseconds(9_000),
      )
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
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 30_000) }
    accounts.updateData { other }

    progress.pull(other, book.id)
    val _ = progress.push(other, book.id)
    progress.syncAll(other, emptyList(), progress.beginRead(), pendingFiles = emptySet())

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
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 30_000) }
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
    repo.updateBook(book.id) { it.copy(status = BookCategory.CURRENT, positionInChapter = 30_000) }
    val _ = startReporting()
    playState.value = PlayStateManager.PlayState.Paused
    runCurrent()
  }

  private fun TestScope.startReporting(): ListeningTime {
    val listening = ListeningTime { testScheduler.currentTime }
    playState.value = PlayStateManager.PlayState.Playing(book.id)
    ListeningSessionReporter(
        http,
        accounts,
        PreferencesStore(MemoryDataStore(Preferences(deviceId = "local"))),
        selection,
        states,
        listening,
        progress,
        mockk { every { versionName } returns "test" },
      )
      .start(backgroundScope)
    runCurrent()
    return listening
  }
}
