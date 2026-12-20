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
  private val proposal =
    RemotePosition(original, chapter.id, 30_000, Instant.fromEpochSeconds(42), 1.5F)

  @Test
  fun `a retry keeps its identity when the local speed changes`() {
    val refreshed = original.update { it.copy(playbackSpeed = 1.25F) }
    val retry = proposal.copy(book = refreshed)
    val failures = FailedImports()
    failures.record(proposal, RemotePositionResult.Retry)
    assertEquals(retry.copy(speed = null), failures.retry(retry))
  }

  @Test
  fun `each change from another device has its own identity`() {
    val changes =
      listOf(
        proposal.copy(book = book(listOf(chapter))),
        proposal.copy(chapterId = ChapterId("new")),
        proposal.copy(positionInChapter = 35_000),
        proposal.copy(playedAt = proposal.playedAt + 1.seconds),
        proposal.copy(speed = 1.75F),
      )
    val failures = FailedImports()
    failures.record(proposal, RemotePositionResult.Retry)
    for (next in changes) {
      val refreshed = next.copy(book = next.book.update { it.copy(playbackSpeed = 1.25F) })
      assertEquals(refreshed, failures.retry(refreshed))
    }
  }

  @Test
  fun `only commands for the same book and field conflict`() {
    val id = original.id
    val other = BookId("other")
    assertTrue(CommandEffect.Position.conflictsWith(proposal, id))
    assertFalse(CommandEffect.Position.conflictsWith(proposal, other))
    assertFalse(CommandEffect.Settings.conflictsWith(proposal, id))
    assertTrue(CommandEffect.Speed.conflictsWith(proposal, id))
    assertFalse(CommandEffect.Speed.conflictsWith(proposal.copy(speed = null), id))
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
      assertTrue(coordinator.conflictsWith(proposal))
      pending.cancel()
      pending.join()
      assertFalse(coordinator.conflictsWith(proposal))
    }

  @Test
  fun `a local seek wins even if it went back to the same time`() {
    val local = original.content.copy(lastPlayedAt = proposal.playedAt + 1.seconds)
    assertEquals(RemotePositionResult.LocalChange, proposal.check(local))
  }
}
