package voice.features.folderPicker.folderPicker

import android.net.Uri
import voice.core.data.folders.FolderType

data class FolderPickerViewState(
  val items: List<Item>,
  val showActions: Boolean = true,
  val loading: Boolean = false,
) {

  data class Item(
    val name: String,
    val id: Uri,
    val folderType: FolderType,
    val hasAccess: Boolean = true,
    // the books Voice found in a folder without a layout
    val bookCount: Int = 0,
  ) : Comparable<Item> {
    override fun compareTo(other: Item): Int {
      return compareValuesBy(this, other, { it.folderType }, { it.name })
    }
  }
}
