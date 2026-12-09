package voice.features.folderPicker.findBooks

import android.net.Uri
import voice.core.scanner.BookPreview

internal data class FindBooksViewState(
  val folderName: String,
  val loading: Boolean,
  val bookCount: Int,
  val rows: List<Row>,
  val focusedRow: Int?,
  // the rows offer Split and Join
  val fixing: Boolean,
  // the whole folder can become one book
  val joinAll: Boolean,
  val sheet: Sheet?,
  val confirmSave: Boolean,
  val editing: Boolean,
  val onboarding: Boolean,
) {

  sealed interface Row {
    // 0 for what is directly in the chosen folder
    val depth: Int
  }

  data class Entry(
    val uri: Uri,
    val name: String,
    override val depth: Int,
    val content: Content,
    val action: Action?,
    // null until Voice read the book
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
