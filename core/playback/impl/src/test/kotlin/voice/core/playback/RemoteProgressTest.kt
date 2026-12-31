package voice.core.playback

import android.database.sqlite.SQLiteFullException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.common.DispatcherProvider
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ReadingProgress
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.data.withProgress
import voice.core.playback.player.FakeSleepTimer
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.session.search.book
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerState
import voice.core.store.Store

class RemoteProgressTest {
  private val first =
    Chapter(
      id = ChapterId("chapter"),
      name = "Chapter",
      duration = 60_000,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      markData = emptyList(),
      fileSize = 0,
    )
  private val playedAt = Instant.fromEpochSeconds(42)
  private val second = first.copy(id = ChapterId("second"))
  private var current = book(listOf(first, second))
  private val repo =
    mockk<BookRepository> {
      coEvery { get(current.id) } answers { current }
      coEvery { updateBooks(setOf(current.id), any()) } answers
        {
          current = current.update(secondArg<(BookContent) -> BookContent>())
        }
    }
  private val coordinator = PlaybackCoordinator(PlayStateManager(), mockk(relaxUnitFun = true))
  private val selection = CurrentBookStore(Store(current.id)) { true }
  private val sleepTimer = FakeSleepTimer()
  private val progress =
    RemoteProgressImpl(
      repo,
      coordinator,
      LoadedBookProgress(repo, coordinator),
      LastPlaybackSpeedStore(Store(1.75F)),
      ChapterTimer(
        lazyOf(sleepTimer),
        selection,
        DispatcherProvider(mainImmediate = EmptyCoroutineContext),
      ),
    )

  private fun jumpToSecondChapter(positionMs: Long) =
    RemotePosition(
      current,
      ReadingProgress.InProgress(BookPosition(second.id, positionMs)),
      playedAt,
    )

  private fun finish() = RemotePosition(current, ReadingProgress.Finished, playedAt)

  @Test
  fun `a remote finish before first play turns off the selected book's chapter timer`() = runTest {
    current = book(current.chapters, current.id, positionInChapter = 943)
    sleepTimer.enable(SleepTimerMode.EndOfChapter())

    assertEquals(setOf(current.id), progress.apply(listOf(finish())))

    assertEquals(BookCategory.FINISHED, current.content.status)
    assertEquals(SleepTimerState.Disabled, sleepTimer.state.value)
  }

  @Test
  fun `a remote finish keeps the chapter timer for another selected book`() = runTest {
    selection.selectPlaying(BookId("other"))
    sleepTimer.enable(SleepTimerMode.EndOfChapter())

    assertEquals(setOf(current.id), progress.apply(listOf(finish())))
    assertEquals(SleepTimerState.Enabled.WithEndOfChapter(), sleepTimer.state.value)
  }

  @Test
  fun `a remote finish keeps a timer with a duration`() = runTest {
    sleepTimer.enable(SleepTimerMode.TimedWithDuration(30.seconds))

    assertEquals(setOf(current.id), progress.apply(listOf(finish())))
    assertEquals(SleepTimerState.Enabled.WithDuration(30.seconds), sleepTimer.state.value)
  }

  @Test
  fun `confirming an unchanged finish keeps the chapter timer`() = runTest {
    current = current.update { it.withProgress(ReadingProgress.Finished) }
    sleepTimer.enable(SleepTimerMode.EndOfChapter())

    assertEquals(setOf(current.id), progress.apply(listOf(finish())))
    assertEquals(SleepTimerState.Enabled.WithEndOfChapter(), sleepTimer.state.value)
  }

  @Test
  fun `a book first played on another device starts at the local default speed`() = runTest {
    sleepTimer.enable(SleepTimerMode.EndOfChapter())
    val jump = jumpToSecondChapter(20_000)
    assertEquals(setOf(current.id), progress.apply(listOf(jump)))
    assertEquals(80_000L, current.position)
    assertEquals(1.75F, current.content.playbackSpeed)
    assertEquals(SleepTimerState.Enabled.WithEndOfChapter(), sleepTimer.state.value)
  }

  @Test
  fun `a failed write for an unloaded book leaves it unconfirmed`() = runTest {
    coEvery { repo.updateBooks(setOf(current.id), any()) } answers
      {
        val _ = current.update(secondArg<(BookContent) -> BookContent>())
        throw SQLiteFullException()
      }
    sleepTimer.enable(SleepTimerMode.EndOfChapter())
    assertEquals(emptySet(), progress.apply(listOf(finish())))
    assertEquals(SleepTimerState.Enabled.WithEndOfChapter(), sleepTimer.state.value)
    coVerify(exactly = 1) { repo.updateBooks(setOf(current.id), any()) }
  }

  @Test
  fun `a remote finish rejected at the final check keeps the chapter timer`() = runTest {
    coEvery { repo.updateBooks(setOf(current.id), any()) } answers
      {
        current = current.update { it.copy(lastPlayedAt = playedAt + 1.seconds) }
        current = current.update(secondArg<(BookContent) -> BookContent>())
      }
    sleepTimer.enable(SleepTimerMode.EndOfChapter())

    assertEquals(emptySet(), progress.apply(listOf(finish())))
    assertEquals(SleepTimerState.Enabled.WithEndOfChapter(), sleepTimer.state.value)
  }

  @Test
  fun `a missing book cannot confirm even an unchanged position`() = runTest {
    val unchanged = RemotePosition(current, ReadingProgress.NotStarted, playedAt)
    coEvery { repo.get(current.id) } returns null

    assertEquals(emptySet(), progress.apply(listOf(unchanged)))
  }

  @Test
  fun `a local seek to the proposed position takes priority over confirmation`() = runTest {
    val jump = jumpToSecondChapter(20_000)
    current = current.update {
      it.withProgress(jump.progress).copy(lastPlayedAt = playedAt + 1.seconds)
    }

    assertEquals(emptySet(), progress.apply(listOf(jump)))
  }

  @Test
  fun `a status change can arrive at the same position but cannot replace a newer status`() =
    runTest {
      val atStart =
        RemotePosition(current, ReadingProgress.InProgress(BookPosition(first.id, 0)), playedAt)
      assertEquals(setOf(current.id), progress.apply(listOf(atStart)))
      assertEquals(0L, current.position)
      assertEquals(BookCategory.CURRENT, current.content.status)

      val repeat = atStart.copy(book = current)
      current = current.update { it.withProgress(ReadingProgress.Finished) }
      assertEquals(emptySet(), progress.apply(listOf(repeat)))
      assertEquals(BookCategory.FINISHED, current.content.status)
    }

  @Test
  fun `a queued import retries when the same files change length`() = runTest {
    current = book(current.chapters, current.id, positionInChapter = 5_000)
    val jump = jumpToSecondChapter(10_000)

    val queued = coordinator.writeRemotePositions {
      val result = async { progress.apply(listOf(jump)) }
      runCurrent()
      current =
        current.copy(
          chapters = listOf(first.copy(duration = 80_000), second.copy(duration = 40_000)),
        )
      result
    }

    assertEquals(emptySet(), queued.await())
    assertEquals(5_000L, current.position)
    val retry =
      RemotePosition(
        current,
        ReadingProgress.InProgress(BookPosition(first.id, 70_000)),
        jump.playedAt,
      )
    assertEquals(setOf(current.id), progress.apply(listOf(retry)))
    assertEquals(70_000L, current.position)
  }

  @Test
  fun `only a position change for the same book blocks an import`() = runTest {
    coordinator.order.loadedCommand(current.id, CommandEffect.Settings) {
      assertFalse(coordinator.busy(current.id))
    }
    coordinator.order.loadedCommand(current.id, CommandEffect.Position) {
      assertTrue(coordinator.busy(current.id))
      assertFalse(coordinator.busy(BookId("other")))
    }
  }

  @Test
  fun `a local speed change leaves the position import independent of speed`() = runTest {
    val jump = jumpToSecondChapter(30_000)
    current = current.update { it.copy(playbackSpeed = 1.25F) }
    assertEquals(setOf(current.id), progress.apply(listOf(jump)))
    assertEquals(1.25F, current.content.playbackSpeed)
    assertEquals(30_000L, current.content.positionInChapter)

    val samePlace = jump.copy(book = current, playedAt = playedAt + 1.seconds)
    current = current.update { it.copy(playbackSpeed = 2F) }
    assertEquals(setOf(current.id), progress.apply(listOf(samePlace)))
    assertEquals(2F, current.content.playbackSpeed)
    assertEquals(playedAt, current.content.lastPlayedAt)
    coVerify(exactly = 1) { repo.updateBooks(any(), any()) }
  }

  @Test
  fun `a local seek wins even if it went back to the same time`() = runTest {
    val jump = jumpToSecondChapter(30_000)
    current = current.update { it.copy(lastPlayedAt = playedAt + 1.seconds) }
    assertEquals(emptySet(), progress.apply(listOf(jump)))
  }
}
