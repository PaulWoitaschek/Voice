package voice.features.folderPicker.selectType

import kotlin.time.Duration

internal data class SelectFolderTypeViewState(
  val folderName: String,
  val loading: Boolean,
  val selectedMode: FolderMode,
  val guessedMode: FolderMode?,
  val books: List<Book>,
  val options: List<Option>,
  val editing: Boolean,
  val onboarding: Boolean,
) {

  data class Book(
    val name: String,
    val author: String?,
    val fileCount: Int,
    val partCount: Int,
    val possibleBookCount: Int,
    val duration: Duration? = null,
    val analyzing: Boolean = false,
  )

  data class Option(
    val mode: FolderMode,
    val books: List<Book>,
  )
}
