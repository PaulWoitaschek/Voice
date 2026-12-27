package voice.features.folderPicker.findBooks

import android.net.Uri
import voice.core.scanner.BookPreview

internal data class FindBooksViewState(
  val folderName: String,
  val loading: Boolean,
  val bookCount: Int,
  val rows: List<Row>,
  val focusedRow: Int?,
  val fixing: Boolean,
  val joinAll: Boolean,
  val sheet: BookChange?,
  val confirmSave: Boolean,
  val editing: Boolean,
  val onboarding: Boolean,
) {

  sealed interface Row {
    val depth: Int
  }

  data class Entry(
    val uri: Uri,
    val name: String,
    override val depth: Int,
    val content: Content,
    val action: Action?,
    val preview: BookPreview? = null,
  ) : Row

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
}

internal sealed interface BookChange {
  val target: Uri
  val name: String

  data class Split(
    override val target: Uri,
    override val name: String,
    val books: List<String>,
  ) : BookChange

  data class Join(
    override val target: Uri,
    override val name: String,
    val books: Int,
    val chapters: Int,
  ) : BookChange
}
