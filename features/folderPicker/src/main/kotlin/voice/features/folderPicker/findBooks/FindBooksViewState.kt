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
  val editing: Boolean,
  val onboarding: Boolean,
) {

  sealed interface Entry {
    // the folder a tap splits or joins, null for a file that is the only thing to tap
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
  )
}
