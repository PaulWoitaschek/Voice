package voice.features.bookOverview.freeBooks

import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.data.BookId
import voice.core.data.audioSeriesId
import voice.core.data.repo.BookRepository
import voice.core.freebooks.FreeBookLibrary
import voice.features.bookOverview.book
import voice.features.bookOverview.bottomSheet.BottomSheetItem
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

class LibraryFreeBooksTest {

  private val emma = book(time = 0, id = BookId("podcast://series/emma"), name = "Emma")
  private val library =
    mockk<FreeBookLibrary>(relaxUnitFun = true) {
      coEvery { isFirstFreeBook(emma.id) } returns true
    }
  private val repo =
    mockk<BookRepository> {
      coEvery { get(emma.id) } returns emma
    }
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val freeBooks =
    LibraryFreeBooks(
      library = library,
      repo = repo,
      navigator = navigator,
      analytics = analytics,
    )

  @Test
  fun `library, an audio series, remove from library, the book and its download are gone and undo comes`() =
    runTest {
      freeBooks.remove(emma.id)

      coVerify { library.remove(emma.id) }
      verify {
        analytics.event("free_book_remove", mapOf("kind" to "series", "first" to "true"))
      }
      freeBooks.removed.test {
        assertEquals(expected = RemovedFreeBook(emma.id, "Emma"), actual = awaitItem())
      }
    }

  @Test
  fun `a removed book leaves its player screen`() = runTest {
    freeBooks.remove(emma.id)

    coVerifyOrder {
      navigator.remove(Destination.Playback(emma.id))
      library.remove(emma.id)
    }
  }

  @Test
  fun `after the remove, undo, the book is back with its place`() = runTest {
    freeBooks.remove(emma.id)

    freeBooks.restore(emma.id)

    coVerify { library.restore(emma.id) }
  }

  @Test
  fun `undo tells analytics that the book is back`() = runTest {
    freeBooks.remove(emma.id)

    freeBooks.restore(emma.id)

    verify { analytics.event("free_book_restore", mapOf("kind" to "series")) }
  }

  @Test
  fun `the book menu of an audio series has remove from library`() = runTest {
    val viewModel = RemoveFreeBookViewModel(freeBooks)

    assertEquals(
      expected = listOf(BottomSheetItem.RemoveFromLibrary),
      actual = viewModel.items(emma.id),
    )
    assertEquals(expected = emptyList(), actual = viewModel.items(BookId("abs://item/1")))
    assertEquals(expected = emptyList(), actual = viewModel.items(BookId("content://book")))
  }

  @Test
  fun `books from a personal feed have no remove from library action`() = runTest {
    val viewModel = RemoveFreeBookViewModel(freeBooks)
    val season = audioSeriesId("rss/berlin/2")

    assertEquals(emptyList(), viewModel.items(season))
    viewModel.onItemClick(season, BottomSheetItem.RemoveFromLibrary)

    coVerify(exactly = 0) { library.remove(any()) }
    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `remove from library in the book menu removes the book`() = runTest {
    val viewModel = RemoveFreeBookViewModel(freeBooks)

    viewModel.onItemClick(emma.id, BottomSheetItem.Hide)
    coVerify(exactly = 0) { library.remove(any()) }

    viewModel.onItemClick(emma.id, BottomSheetItem.RemoveFromLibrary)
    coVerify { library.remove(emma.id) }
  }

  @Test
  fun `the library opens the free audio series`() {
    freeBooks.open()

    verify { navigator.goTo(Destination.FreeBooks(Origin.Default)) }
  }
}
