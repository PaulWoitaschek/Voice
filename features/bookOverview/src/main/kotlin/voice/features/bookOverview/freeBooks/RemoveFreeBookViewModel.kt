package voice.features.bookOverview.freeBooks

import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn
import voice.core.data.BookId
import voice.core.data.isCatalogSeries
import voice.features.bookOverview.bottomSheet.BottomSheetItem
import voice.features.bookOverview.bottomSheet.BottomSheetItemViewModel
import voice.features.bookOverview.di.BookActionsScope

@SingleIn(BookActionsScope::class)
@ContributesIntoSet(BookActionsScope::class)
class RemoveFreeBookViewModel(private val freeBooks: LibraryFreeBooks) : BottomSheetItemViewModel {

  override suspend fun items(bookId: BookId): List<BottomSheetItem> {
    return if (bookId.isCatalogSeries) listOf(BottomSheetItem.RemoveFromLibrary) else emptyList()
  }

  override suspend fun onItemClick(
    bookId: BookId,
    item: BottomSheetItem,
  ) {
    if (item == BottomSheetItem.RemoveFromLibrary && bookId.isCatalogSeries)
      freeBooks.remove(bookId)
  }
}
