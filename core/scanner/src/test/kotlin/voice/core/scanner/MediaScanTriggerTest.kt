package voice.core.scanner

import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.playback.playstate.PlayStateManager

class MediaScanTriggerTest {

  private val scope = TestScope()
  private val scanner = mockk<MediaScanner>()
  private val state =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val coverScanner = mockk<CoverScanner>()
  private val folderGuessTracker = mockk<FolderGuessTracker>(relaxUnitFun = true)
  private val trigger =
    MediaScanTrigger(
      audiobookFolders = mockk { every { all() } returns flowOf(emptyMap()) },
      scanner = scanner,
      playState = PlayStateManager(state),
      folderGuessTracker = folderGuessTracker,
      coverScanner = coverScanner,
      bookRepo = mockk { coEvery { all() } returns emptyList() },
      documentFileFactory = mockk(),
      dispatcherProvider =
        DispatcherProvider(scope.coroutineContext, scope.coroutineContext, scope.coroutineContext),
    )

  @Test
  fun `a deferred scan runs again when the listener pauses`() = scope.runTest {
    val id = BookId("playing")
    state.value = PlayStateManager.PlayState.Playing(id)
    coEvery { scanner.scan(any()) } returnsMany listOf(setOf(id), emptySet())
    coEvery { coverScanner.scan(any()) } just Runs

    trigger.scan()
    runCurrent()
    coVerify(exactly = 1) {
      val _ = scanner.scan(any())
    }

    state.value = PlayStateManager.PlayState.Paused
    runCurrent()
    coVerify(exactly = 2) {
      val _ = scanner.scan(any())
    }
  }

  @Test
  fun `a pending seek while paused leaves time between scans`() = scope.runTest {
    val id = BookId("paused")
    val times = mutableListOf<Long>()
    coEvery { scanner.scan(any()) } coAnswers
      {
        times += testScheduler.currentTime
        if (times.size < 3) setOf(id) else emptySet()
      }
    coEvery { coverScanner.scan(any()) } just Runs

    trigger.scan()
    advanceUntilIdle()

    assertEquals(listOf(0L, 200L, 400L), times)
  }

  @Test
  fun `a request while covers are looked for scans again`() = scope.runTest {
    val coversDone = CompletableDeferred<Unit>()
    coEvery { scanner.scan(any()) } returns emptySet()
    coEvery { coverScanner.scan(any()) } coAnswers { coversDone.await() }

    trigger.scan()
    runCurrent()
    trigger.scan()
    runCurrent()

    coVerify(exactly = 2) {
      val _ = scanner.scan(any())
    }
    coversDone.complete(Unit)
  }

  @Test
  fun `a request while books are looked for does not scan again`() = scope.runTest {
    val booksDone = CompletableDeferred<Unit>()
    coEvery { scanner.scan(any()) } coAnswers
      {
        booksDone.await()
        emptySet()
      }
    coEvery { coverScanner.scan(any()) } just Runs

    trigger.scan()
    runCurrent()
    trigger.scan()
    booksDone.complete(Unit)
    runCurrent()

    coVerify(exactly = 1) {
      val _ = scanner.scan(any())
    }
  }

  @Test
  fun `a scan counts how the folder guess differs`() = scope.runTest {
    coEvery { scanner.scan(any()) } returns emptySet()
    coEvery { coverScanner.scan(any()) } just Runs

    trigger.scan()
    runCurrent()

    coVerify(exactly = 1) { folderGuessTracker.track(any()) }
  }
}
