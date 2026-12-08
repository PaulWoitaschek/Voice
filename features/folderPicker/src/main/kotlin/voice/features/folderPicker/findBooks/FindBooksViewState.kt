package voice.features.folderPicker.findBooks

import android.net.Uri
import voice.core.scanner.BookPreview

internal data class FindBooksViewState(
  val folderName: String,
  val loading: Boolean,
  val bookCount: Int,
  val rows: List<Row>,
  // the row of the book or series the library opened the folder for
  val focusedRow: Int?,
  // whether the rows offer Split and Join. Else they only show the books.
  val fixing: Boolean,
  // whether the rows have a button, or open a sheet on a tap
  val buttons: Boolean,
  // whether the chosen folder holds books, so all of it can become one book
  val joinAll: Boolean,
  val sheet: Sheet?,
  // asks before a saved change loses a name or cover the listener set
  val confirmSave: Boolean,
  val editing: Boolean,
  val onboarding: Boolean,
) {

  sealed interface Row {
    // how deep the row is in the chosen folder, 0 for what is directly in it
    val depth: Int
  }

  data class Entry(
    val uri: Uri,
    val name: String,
    override val depth: Int,
    val content: Content,
    // null for a single file and for a book with nothing to split
    val action: Action?,
    // what the library will show for a book, once Voice read its files
    val preview: BookPreview? = null,
  ) : Row

  // the rest of a long folder
  data class More(
    val folder: Uri,
    val count: Int,
    override val depth: Int,
  ) : Row

  sealed interface Content {
    data object File : Content

    data class Book(val chapters: Int) : Content

    data class Books(
      val count: Int,
      val series: Boolean,
    ) : Content
  }

  enum class Action {
    Split,
    Join,
  }

  sealed interface Sheet {
    val name: String

    data class Split(
      val uri: Uri,
      override val name: String,
      // the folders and files that become books
      val books: List<String>,
    ) : Sheet

    data class Join(
      val uri: Uri,
      override val name: String,
      val books: Int,
      val chapters: Int,
    ) : Sheet
  }
}
