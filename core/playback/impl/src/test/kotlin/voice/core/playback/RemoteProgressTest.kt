package voice.core.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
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
  private val proposal = RemotePosition(original, chapter.id, 30_000, Instant.fromEpochSeconds(42))

  @Test
  fun `only a position change for the same book blocks an import`() = runTest {
    val coordinator = PlaybackCoordinator(PlayStateManager())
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
      val coordinator = PlaybackCoordinator(PlayStateManager())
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
