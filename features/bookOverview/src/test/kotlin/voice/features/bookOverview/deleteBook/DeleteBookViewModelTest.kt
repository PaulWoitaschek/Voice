package voice.features.bookOverview.deleteBook

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.playback.PlayerController
import voice.features.bookOverview.MemoryStore
import voice.features.bookOverview.book
import voice.features.bookOverview.bottomSheet.BottomSheetItem
import voice.features.bookOverview.chapter
import voice.navigation.Destination
import voice.navigation.Navigator

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DeleteBookViewModelTest {

  private val dispatcher = StandardTestDispatcher()
  private val book =
    book(
      chapters = listOf(chapter(), chapter(), chapter()),
      id = BookId("content://$AUTHORITY/document/book"),
    )
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val playerController = mockk<PlayerController>(relaxUnitFun = true)
  private val currentBookStore =
    MemoryStore<BookId?>(book.id).let { CurrentBookStore(it.data, it::updateData) { true } }

  private val viewModel =
    DeleteBookViewModel(
      application = ApplicationProvider.getApplicationContext(),
      mediaScanTrigger = mockk(relaxed = true),
      repo =
        mockk<BookRepository> {
          coEvery { get(book.id) } returns book
        },
      navigator = navigator,
      playerController = playerController,
      currentBookStore = currentBookStore,
      dispatcherProvider =
        DispatcherProvider(
          main = dispatcher,
          io = dispatcher + onIoDispatcher.asContextElement(true),
          mainImmediate = dispatcher,
        ),
    )

  @Test
  fun `only a book with files on the device can be deleted`() =
    runTest(dispatcher) {
      assertEquals(listOf(BottomSheetItem.DeleteBook), viewModel.items(book.id))
      assertEquals(emptyList(), viewModel.items(BookId("abs://item/dune")))
      assertEquals(emptyList(), viewModel.items(BookId("podcast://series/emma")))
    }

  @Test
  fun `the sheet shows how many files get deleted`() =
    runTest(dispatcher) {
      viewModel.onItemClick(book.id, BottomSheetItem.DeleteBook)

      assertEquals(expected = 3, actual = viewModel.state.value?.fileCount)
    }

  @Test
  fun `deleting a book closes its player`() =
    runTest(dispatcher) {
      Robolectric.setupContentProvider(DocumentsProvider::class.java, AUTHORITY)

      delete()

      verify { navigator.remove(Destination.Playback(book.id)) }
    }

  @Test
  fun `a failed deletion keeps the player`() =
    runTest(dispatcher) {
      delete()

      verify(exactly = 0) { navigator.remove(any()) }
      verify(exactly = 0) { playerController.unload(any()) }
      assertEquals(expected = book.id, actual = currentBookStore.data.first())
    }

  @Test
  fun `deleting the current book stops playback and clears the current book`() =
    runTest(dispatcher) {
      Robolectric.setupContentProvider(DocumentsProvider::class.java, AUTHORITY)

      delete()

      verify { playerController.unload(book.id) }
      assertNull(currentBookStore.data.first())
    }

  @Test
  fun `deleting a book that is not the current book unloads only it and keeps the current book`() =
    runTest(dispatcher) {
      Robolectric.setupContentProvider(DocumentsProvider::class.java, AUTHORITY)
      val otherBook = BookId("other")
      currentBookStore.selectPlaying(otherBook)

      delete()

      verify { playerController.unload(book.id) }
      verify(exactly = 0) { playerController.unload(otherBook) }
      assertEquals(expected = otherBook, actual = currentBookStore.data.first())
    }

  private suspend fun TestScope.delete() {
    viewModel.onItemClick(book.id, BottomSheetItem.DeleteBook)
    viewModel.onDeleteCheckBoxCheck(true)
    viewModel.onConfirmDeletion()
    advanceUntilIdle()
  }

  class DocumentsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(
      method: String,
      arg: String?,
      extras: Bundle?,
    ): Bundle {
      // platform: a provider can take seconds to delete a folder, which blocks the main thread into
      // an ANR
      check(onIoDispatcher.get() == true)
      return Bundle()
    }

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(
      uri: Uri,
      values: ContentValues?,
    ): Uri? = null

    override fun delete(
      uri: Uri,
      selection: String?,
      selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
      uri: Uri,
      values: ContentValues?,
      selection: String?,
      selectionArgs: Array<out String>?,
    ): Int = 0
  }
}

private const val AUTHORITY = "voice.test.documents"

private val onIoDispatcher = ThreadLocal.withInitial { false }
