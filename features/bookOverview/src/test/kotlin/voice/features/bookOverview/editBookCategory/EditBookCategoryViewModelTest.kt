package voice.features.bookOverview.editBookCategory

import io.mockk.coVerifySequence
import io.mockk.mockk
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.playback.PlayerController
import voice.features.bookOverview.bottomSheet.BottomSheetItem

class EditBookCategoryViewModelTest {
  @Test
  fun `each status names the book and category`() = runTest {
    val player = mockk<PlayerController>(relaxUnitFun = true)
    val viewModel = EditBookCategoryViewModel(player)
    val book = BookId("book")

    viewModel.onItemClick(book, BottomSheetItem.BookCategoryMarkAsNotStarted)
    viewModel.onItemClick(book, BottomSheetItem.BookCategoryMarkAsCurrent)
    viewModel.onItemClick(book, BottomSheetItem.BookCategoryMarkAsCompleted)

    coVerifySequence {
      player.markBook(book, BookCategory.NOT_STARTED)
      player.markBook(book, BookCategory.CURRENT)
      player.markBook(book, BookCategory.FINISHED)
    }
  }
}
