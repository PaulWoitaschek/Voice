package voice.core.playback

import android.database.sqlite.SQLiteFullException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.async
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
import voice.core.settings.LastPlaybackSpeedSetting
import voice.core.settings.Setting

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
  private val first = chapter.copy(duration = 60_000)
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
  private val progress =
    RemoteProgressImpl(
      repo,
      coordinator,
      LoadedBookProgress(repo, coordinator),
      LastPlaybackSpeedSetting(Setting(1.75F)),
    )

  private fun jumpToSecondChapter(positionMs: Long) =
    RemotePosition(
      current,
      ReadingProgress.InProgress(BookPosition(second.id, positionMs)),
      proposal.playedAt,
    )

  @Test
  fun `a book first played on another device starts at the local default speed`() = runTest {
    val jump = jumpToSecondChapter(20_000)
    assertEquals(RemotePositionResult.Applied, progress.apply(listOf(jump))[current.id])
    assertEquals(80_000L, current.position)
    assertEquals(1.75F, current.content.playbackSpeed)
  }

  @Test
  fun `a failed write for an unloaded book returns Retry`() = runTest {
    coEvery { repo.updateBooks(setOf(current.id), any()) } throws SQLiteFullException()
    val jump = jumpToSecondChapter(20_000)
    assertEquals(RemotePositionResult.Retry, progress.apply(listOf(jump))[current.id])
    coVerify(exactly = 1) { repo.updateBooks(setOf(current.id), any()) }
  }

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
    coordinator.order.loadedCommand(original.id, CommandEffect.Settings) {
      assertFalse(coordinator.busy(original.id))
    }
    coordinator.order.loadedCommand(original.id, CommandEffect.Position) {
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
  fun `a local seek wins even if it went back to the same time`() {
    val local = original.content.copy(lastPlayedAt = proposal.playedAt + 1.seconds)
    assertEquals(RemotePositionResult.LocalChange, proposal.check(local, blocked = false))
  }
}
