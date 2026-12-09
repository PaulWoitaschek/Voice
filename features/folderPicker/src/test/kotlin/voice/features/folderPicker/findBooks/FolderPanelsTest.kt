package voice.features.folderPicker.findBooks

import android.net.Uri
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import voice.features.folderPicker.findBooks.FindBooksViewState.Content

class FolderPanelsTest {

  private val uri = mockk<Uri>()

  private fun book(depth: Int) = FindBooksViewState.Entry(uri, "book", depth, Content.Book(3), null)

  private fun folder(depth: Int) =
    FindBooksViewState.Entry(uri, "folder", depth, Content.Books(2, series = false), null)

  @Test
  fun `a book directly in the chosen folder is in no panel`() {
    assertEquals(
      expected = listOf(RowPanels(level = 0, opens = false, endsFrom = null)),
      actual = listOf(book(0)).panels(),
    )
  }

  @Test
  fun `a folder is the top of its panel, and its last row is the end`() {
    assertEquals(
      expected =
        listOf(
          RowPanels(level = 1, opens = true, endsFrom = null),
          RowPanels(level = 1, opens = false, endsFrom = null),
          RowPanels(level = 1, opens = false, endsFrom = 1),
          RowPanels(level = 0, opens = false, endsFrom = null),
        ),
      actual = listOf(folder(0), book(1), book(1), book(0)).panels(),
    )
  }

  @Test
  fun `two folders in a row are two panels`() {
    assertEquals(
      expected =
        listOf(
          RowPanels(level = 1, opens = true, endsFrom = null),
          RowPanels(level = 1, opens = false, endsFrom = 1),
          RowPanels(level = 1, opens = true, endsFrom = null),
          RowPanels(level = 1, opens = false, endsFrom = 1),
        ),
      actual = listOf(folder(0), book(1), folder(0), book(1)).panels(),
    )
  }

  @Test
  fun `the last row of nested folders ends all of their panels`() {
    assertEquals(
      expected =
        listOf(
          RowPanels(level = 1, opens = true, endsFrom = null),
          RowPanels(level = 2, opens = true, endsFrom = null),
          RowPanels(level = 3, opens = true, endsFrom = null),
          RowPanels(level = 3, opens = false, endsFrom = 3),
          RowPanels(level = 2, opens = false, endsFrom = 1),
        ),
      actual = listOf(folder(0), folder(1), folder(2), book(3), book(2)).panels(),
    )
  }

  @Test
  fun `Show more is inside the panel of its folder`() {
    assertEquals(
      expected =
        listOf(
          RowPanels(level = 1, opens = true, endsFrom = null),
          RowPanels(level = 1, opens = false, endsFrom = null),
          RowPanels(level = 1, opens = false, endsFrom = 1),
        ),
      actual = listOf(folder(0), book(1), FindBooksViewState.More(uri, 157, 1)).panels(),
    )
  }
}
