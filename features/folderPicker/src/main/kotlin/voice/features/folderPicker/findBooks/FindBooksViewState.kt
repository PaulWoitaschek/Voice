package voice.features.folderPicker.findBooks

import android.net.Uri
import voice.core.data.folders.FolderContent
import voice.features.folderPicker.selectType.SelectFolderTypeViewState

internal data class FindBooksViewState(
  val folderName: String,
  val loading: Boolean,
  val bookCount: Int,
  val entries: List<Entry>,
  val sheet: Sheet?,
  // whether a row can be tapped, so the hint to tap one makes sense
  val hint: Boolean,
  // whether the chosen folder holds books, so the button below the list can make it one book
  val folderOption: Boolean,
  val editing: Boolean,
  val onboarding: Boolean,
) {

  sealed interface Entry {
    // the folder a tap asks about, null for a file directly in the chosen folder
    val folder: Uri?
  }

  data class Book(
    val book: SelectFolderTypeViewState.Book,
    override val folder: Uri?,
  ) : Entry

  data class Series(
    val name: String,
    val author: String?,
    val bookCount: Int,
    override val folder: Uri,
  ) : Entry

  data class Sheet(
    val folderName: String,
    val selected: FolderContent,
    val guessed: FolderContent,
    // the books the folder splits into
    val books: List<String>,
    // the folder with books around it, which can become one book. Never the chosen folder.
    val parentName: String? = null,
  )
}
