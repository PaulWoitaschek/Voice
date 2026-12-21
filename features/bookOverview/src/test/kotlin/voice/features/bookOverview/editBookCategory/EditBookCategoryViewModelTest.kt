package voice.features.bookOverview.editBookCategory

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.category
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlayerController
import voice.features.bookOverview.MemoryDataStore
import voice.features.bookOverview.book
import voice.features.bookOverview.bottomSheet.BottomSheetItem
import voice.features.bookOverview.chapter

class EditBookCategoryViewModelTest {

  private val lastChapter = chapter(duration = 7_000)
  private val book = book(chapters = listOf(chapter(duration = 5_000), lastChapter), time = 1_000)

  private val repo =
    mockk<BookRepository> {
      coEvery { get(book.id) } returns book
      coEvery { updateBook(book.id, any()) } just runs
    }

  private val playerController =
    mockk<PlayerController> {
      coEvery { livePlaybackState(any()) } returns null
      every { setPosition(any(), any(), any()) } just runs
      coEvery { resetBook(any(), any()) } just runs
      coEvery { replaceBookPosition(any(), any()) } just runs
    }

  private val currentBookStore = MemoryDataStore<BookId?>(book.id)

  private val viewModel =
    EditBookCategoryViewModel(
      BookCategoryChanger(
        repo,
        playerController,
        CurrentBookStore(currentBookStore),
        LastPlaybackSpeedStore(MemoryDataStore(1.5F)),
      ),
    )

  @Test
  fun `marking a book as completed moves it to the end`() = runTest {
    viewModel.onItemClick(book.id, BottomSheetItem.BookCategoryMarkAsCompleted)

    val update = slot<(BookContent) -> BookContent>()
    coVerify { repo.updateBook(book.id, capture(update)) }
    val updated = update.captured(book.content)
    assertEquals(lastChapter.id, updated.currentChapter)
    assertEquals(7_000, updated.positionInChapter)
  }

  @Test
  fun `a marked book counts as played now and keeps the speed it would have started at`() =
    runTest {
      val before = Clock.System.now()

      viewModel.onItemClick(book.id, BottomSheetItem.BookCategoryMarkAsCurrent)

      val update = slot<(BookContent) -> BookContent>()
      coVerify { repo.updateBook(book.id, capture(update)) }
      val updated = update.captured(book.content)
      assertTrue(updated.lastPlayedAt >= before)
      assertEquals(1.5F, updated.playbackSpeed)
    }

  @Test
  fun `a book in current, mark as completed, the day is kept, and that the book was started`() =
    runTest {
      val before = Clock.System.now()

      val updated = mark(book, BottomSheetItem.BookCategoryMarkAsCompleted)

      assertTrue(updated.markedCompletedAt!! in before..Clock.System.now())
      assertTrue(updated.startedBeforeMark)
    }

  @Test
  fun `a book not started yet, mark as completed, the day is kept, and that the book was not started`() =
    runTest {
      val before = Clock.System.now()

      val updated = mark(book(time = 0), BottomSheetItem.BookCategoryMarkAsCompleted)

      assertTrue(updated.markedCompletedAt!! in before..Clock.System.now())
      assertFalse(updated.startedBeforeMark)
    }

  @Test
  fun `a book marked as completed, mark as current, the mark is gone`() = runTest {
    val marked = book.update {
      mark(book, BottomSheetItem.BookCategoryMarkAsCompleted)
    }
    assertEquals(expected = BookCategory.FINISHED, actual = marked.category)

    val updated = mark(marked, BottomSheetItem.BookCategoryMarkAsCurrent)
    assertNull(updated.markedCompletedAt)
    assertFalse(updated.startedBeforeMark)
  }

  private suspend fun mark(
    book: Book,
    item: BottomSheetItem,
  ): BookContent {
    val update = slot<(BookContent) -> BookContent>()
    coEvery { repo.get(book.id) } returns book
    coEvery { repo.updateBook(book.id, capture(update)) } just runs
    viewModel.onItemClick(book.id, item)
    return update.captured(book.content)
  }

  @Test
  fun `completing the selected playing book seeks to the end without a reset`() = runTest {
    playerHoldsBook(isPlaying = true)

    viewModel.onItemClick(book.id, BottomSheetItem.BookCategoryMarkAsCompleted)

    verify { playerController.setPosition(7_000, lastChapter.id, any()) }
    coVerify(exactly = 0) { playerController.replaceBookPosition(any(), any()) }
    coVerify(exactly = 0) { playerController.resetBook(any(), any()) }
  }

  @Test
  fun `marking the current book as not started requests a reset for that book`() = runTest {
    viewModel.onItemClick(book.id, BottomSheetItem.BookCategoryMarkAsNotStarted)

    coVerify { playerController.resetBook(book.id, 1.5F) }
  }

  @Test
  fun `marking a book as not started after opening another book resets only the marked book`() =
    runTest {
      currentBookStore.updateData { BookId("other") }

      viewModel.onItemClick(book.id, BottomSheetItem.BookCategoryMarkAsNotStarted)

      coVerify { playerController.resetBook(book.id, 1.5F) }
      verify(exactly = 0) { playerController.setPosition(any(), any(), any()) }
      verify(exactly = 0) { playerController.pauseWithRewind(any()) }
    }

  @Test
  fun `marking an unloaded book as completed leaves the player alone`() = runTest {
    currentBookStore.updateData { BookId("other") }

    viewModel.onItemClick(book.id, BottomSheetItem.BookCategoryMarkAsCompleted)

    coVerify { repo.updateBook(book.id, any()) }
    coVerify(exactly = 0) { playerController.replaceBookPosition(any(), any()) }
    verify(exactly = 0) { playerController.setPosition(any(), any(), any()) }
  }

  @Test
  fun `completion skips a book if a scan removed its last chapter before the save`() = runTest {
    playerHoldsBook(isPlaying = false)
    currentBookStore.updateData { BookId("other") }

    viewModel.onItemClick(book.id, BottomSheetItem.BookCategoryMarkAsCompleted)

    val update = slot<(BookContent) -> BookContent>()
    coVerify { playerController.replaceBookPosition(book.id, capture(update)) }
    val scanned = book.content.copy(chapters = listOf(book.chapters.first().id))
    assertEquals(scanned, update.captured(scanned))
  }

  @Test
  fun `completing a paused book after opening another moves the player to the end and keeps the selection`() =
    runTest {
      playerHoldsBook(isPlaying = false)
      val other = BookId("other")
      currentBookStore.updateData { other }

      viewModel.onItemClick(book.id, BottomSheetItem.BookCategoryMarkAsCompleted)

      val update = slot<(BookContent) -> BookContent>()
      coVerify { playerController.replaceBookPosition(book.id, capture(update)) }
      verify(exactly = 0) { playerController.setPosition(any(), any(), any()) }
      assertEquals(other, currentBookStore.data.first())
      val updated = update.captured(book.content)
      assertEquals(lastChapter.id, updated.currentChapter)
      assertEquals(lastChapter.duration, updated.positionInChapter)
      assertTrue(updated.startedBeforeMark)
      assertEquals(updated.lastPlayedAt, updated.markedCompletedAt)
    }

  private fun playerHoldsBook(isPlaying: Boolean) {
    coEvery { playerController.livePlaybackState(book.id) } returns
      LivePlaybackState(
        bookId = book.id,
        chapterId = book.content.currentChapter,
        positionMs = 1_000,
        isPlaying = isPlaying,
        playbackSpeed = 1F,
      )
  }
}
