package voice.core.playback

import io.mockk.coEvery
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ReadingProgress
import voice.core.data.repo.BookRepository
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.session.search.book

class RemoteProgressTest {
  private val chapter =
    Chapter(
      id = ChapterId("chapter"),
      name = "Chapter",
      duration = 100_000,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      markData = emptyList(),
      fileSize = 0,
    )
  private val original = book(listOf(chapter))
  private val proposal =
    RemotePosition(
      original,
      ReadingProgress.InProgress(BookPosition(chapter.id, 30_000)),
      Instant.fromEpochSeconds(42),
    )

  @Test
  fun `a status change can arrive at the same position but cannot replace a newer status`() {
    val atStart = proposal.copy(progress = ReadingProgress.InProgress(BookPosition(chapter.id, 0)))
    val content = original.content
    assertEquals(RemotePositionResult.Applied, atStart.check(content, blocked = false))
    val updated = atStart.applyTo(content)
    assertEquals(0L, updated.positionInChapter)
    assertEquals(BookCategory.CURRENT, updated.status)
    assertEquals(
      RemotePositionResult.LocalChange,
      atStart.check(content.copy(status = BookCategory.FINISHED), blocked = false),
    )
  }

  @Test
  fun `a queued import retries when the same files change length`() = runTest {
    val first = chapter.copy(duration = 60_000)
    val second = first.copy(id = ChapterId("second"))
    var current = book(listOf(first, second), positionInChapter = 5_000)
    val jump =
      RemotePosition(
        current,
        ReadingProgress.InProgress(BookPosition(second.id, 10_000)),
        proposal.playedAt,
      )
    val repo =
      mockk<BookRepository> {
        coEvery { get(current.id) } answers { current }
        coEvery { updateBooks(setOf(current.id), any()) } answers
          {
            current = current.update(secondArg<(BookContent) -> BookContent>())
          }
      }
    val coordinator = PlaybackCoordinator(PlayStateManager(), mockk(relaxUnitFun = true))
    val progress =
      RemoteProgressImpl(
        repo,
        coordinator,
        mockk { coEvery { applyIfLoaded(any()) } returns null },
        LastPlaybackSpeedStore(MemoryDataStore(1F)),
      )

    val queued = coordinator.writeRemotePositions {
      val result = async { progress.apply(listOf(jump)) }
      runCurrent()
      current =
        current.copy(
          chapters = listOf(first.copy(duration = 80_000), second.copy(duration = 40_000)),
        )
      result
    }

    assertEquals(RemotePositionResult.Retry, queued.await()[current.id])
    assertEquals(5_000L, current.position)
    val retry =
      RemotePosition(
        current,
        ReadingProgress.InProgress(BookPosition(first.id, 70_000)),
        jump.playedAt,
      )
    assertEquals(RemotePositionResult.Applied, progress.apply(listOf(retry))[current.id])
    assertEquals(70_000L, current.position)
  }

  @Test
  fun `only a position change for the same book blocks an import`() = runTest {
    val coordinator = PlaybackCoordinator(PlayStateManager(), mockk(relaxUnitFun = true))
    coordinator.command(original.id, CommandEffect.Settings) {
      assertFalse(coordinator.busy(original.id))
    }
    coordinator.command(original.id, CommandEffect.Position) {
      assertTrue(coordinator.busy(original.id))
      assertFalse(coordinator.busy(BookId("other")))
    }
  }

  @Test
  fun `a local speed change leaves the position import independent of speed`() {
    val local = original.content.copy(playbackSpeed = 1.25F)
    assertEquals(RemotePositionResult.Applied, proposal.check(local, blocked = false))
    val saved = proposal.applyTo(local)
    assertEquals(1.25F, saved.playbackSpeed)
    assertEquals(30_000L, saved.positionInChapter)
    val samePlace = proposal.copy(book = original.update { saved })
    assertEquals(
      RemotePositionResult.AlreadyCurrent,
      samePlace.check(saved.copy(playbackSpeed = 2F), blocked = false),
    )
  }

  @Test
  fun `overlapping commands protect the position until the last command completes or is cancelled`() =
    runTest {
      val coordinator = PlaybackCoordinator(PlayStateManager(), mockk(relaxUnitFun = true))
      val gate = CompletableDeferred<Unit>()
      val pending = launch {
        coordinator.command(original.id, CommandEffect.Position) { gate.await() }
      }
      runCurrent()
      coordinator.command(original.id, CommandEffect.Position) {}
      assertTrue(coordinator.hasPositionChange(original.id))
      pending.cancel()
      pending.join()
      assertFalse(coordinator.hasPositionChange(original.id))
    }

  @Test
  fun `a local seek wins even if it went back to the same time`() {
    val local = original.content.copy(lastPlayedAt = proposal.playedAt + 1.seconds)
    assertEquals(RemotePositionResult.LocalChange, proposal.check(local, blocked = false))
  }
}
