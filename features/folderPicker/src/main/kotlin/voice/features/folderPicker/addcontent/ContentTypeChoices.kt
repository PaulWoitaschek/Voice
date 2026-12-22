package voice.features.folderPicker.addcontent

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import voice.core.logging.api.Logger
import voice.core.strings.R as StringsR
import voice.core.ui.OnboardingButton
import voice.core.ui.R as UiR
import voice.features.folderPicker.folderPicker.FileTypeSelection

/**
 * product: Picking a folder is the way to go: it can hold one book or a whole library. A server is
 * the other way to bring books, and a single file is the exception, so they are quieter.
 */
@Composable
internal fun ColumnScope.ContentTypeChoices(
  onAdd: (FileTypeSelection, Uri) -> Unit,
  onFolderPickerCancel: () -> Unit,
  onNoPicker: () -> Unit,
  onConnectAudiobookshelf: () -> Unit,
  onFindFreeBooks: (() -> Unit)?,
  onAddRssFeed: (() -> Unit)?,
) {
  val openDocumentLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) {
        onAdd(FileTypeSelection.File, uri)
      }
    }
  val documentTreeLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
      if (uri != null) {
        onAdd(FileTypeSelection.Folder, uri)
      } else {
        onFolderPickerCancel()
      }
    }
  OnboardingButton(
    text = stringResource(StringsR.string.folder_add_action_folder),
    onClick = {
      try {
        documentTreeLauncher.launch(null)
      } catch (e: ActivityNotFoundException) {
        Logger.w(e, "Could not add folder")
        onNoPicker()
      }
    },
    modifier = Modifier.testTag("choose_folder"),
  )
  OnboardingButton(
    text = stringResource(StringsR.string.folder_add_action_audiobookshelf),
    onClick = onConnectAudiobookshelf,
    primary = false,
  )
  if (onFindFreeBooks != null) {
    OnboardingButton(
      text = stringResource(StringsR.string.free_books_find),
      onClick = onFindFreeBooks,
      primary = false,
      leadingIcon = UiR.drawable.ic_search,
    )
  }
  if (onAddRssFeed != null) {
    OnboardingButton(
      text = stringResource(StringsR.string.rss_add),
      onClick = onAddRssFeed,
      primary = false,
      leadingIcon = UiR.drawable.ic_rss_feed,
    )
  }
  TextButton(
    modifier = Modifier.fillMaxWidth(),
    onClick = {
      try {
        openDocumentLauncher.launch(arrayOf("*/*"))
      } catch (e: ActivityNotFoundException) {
        Logger.w(e, "Could not add file")
        onNoPicker()
      }
    },
  ) {
    Text(stringResource(StringsR.string.folder_add_action_file))
  }
}
