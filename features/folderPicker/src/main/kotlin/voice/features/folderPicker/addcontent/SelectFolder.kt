package voice.features.folderPicker.addcontent

import android.net.Uri
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import voice.core.strings.R as StringsR
import voice.core.ui.OnboardingScaffold
import voice.core.ui.OnboardingStep
import voice.core.ui.VoiceTheme
import voice.features.folderPicker.folderPicker.FileTypeSelection
import voice.navigation.Origin

@Composable
internal fun SelectFolder(
  onBack: () -> Unit,
  onAdd: (FileTypeSelection, Uri) -> Unit,
  onConnectAudiobookshelf: () -> Unit,
  onFolderPickerCancel: () -> Unit,
  onHelpAnswer: (FolderHelpAnswer) -> Unit,
  onOpenLibriVox: () -> Unit,
  onHelpSurvey: () -> Unit,
  onFindFreeBooks: () -> Unit,
  showAudioSeries: Boolean,
  onAddRssFeed: () -> Unit,
  origin: Origin,
  modifier: Modifier = Modifier,
) {
  var help by rememberSaveable { mutableStateOf<FolderHelp?>(null) }
  var helpAnswer by rememberSaveable { mutableStateOf<FolderHelpAnswer?>(null) }
  OnboardingScaffold(
    modifier = modifier,
    step =
      when (origin) {
        Origin.Default -> null
        Origin.Onboarding -> OnboardingStep.AddContent
      },
    onBack = onBack,
    title =
      stringResource(
        when (origin) {
          Origin.Default -> StringsR.string.folder_add_title_default
          Origin.Onboarding -> StringsR.string.folder_add_title_onboarding
        },
      ),
    subtitle = stringResource(StringsR.string.folder_add_subtitle),
    hero = { clock ->
      FolderHero(clock = clock, modifier = Modifier.fillMaxSize())
    },
    details = {
      help?.let {
        Spacer(Modifier.height(24.dp))
        FolderHelpCard(
          help = it,
          answer = helpAnswer,
          onAnswer = { answer ->
            if (answer != helpAnswer) {
              helpAnswer = answer
              onHelpAnswer(answer)
            }
          },
          onLibriVox = onOpenLibriVox,
          onSurvey = onHelpSurvey,
          onFindFreeBooks = onFindFreeBooks.takeIf { showAudioSeries },
        )
      }
    },
    actions = {
      ContentTypeChoices(
        onAdd = onAdd,
        onFolderPickerCancel = {
          help = FolderHelp.PickerClosed
          onFolderPickerCancel()
        },
        onNoPicker = { help = FolderHelp.NoPicker },
        onConnectAudiobookshelf = onConnectAudiobookshelf,
        showAudioSeries = showAudioSeries,
        onFindFreeBooks = onFindFreeBooks,
        onAddRssFeed = onAddRssFeed,
      )
    },
  )
}

@Composable
@Preview
private fun SelectFolderPreview() {
  VoiceTheme {
    SelectFolder(
      onBack = {},
      onAdd = { _, _ -> },
      onConnectAudiobookshelf = {},
      onFolderPickerCancel = {},
      onHelpAnswer = {},
      onOpenLibriVox = {},
      onHelpSurvey = {},
      onFindFreeBooks = {},
      showAudioSeries = false,
      onAddRssFeed = {},
      origin = Origin.Onboarding,
    )
  }
}

@Composable
@Preview
@Preview(fontScale = 2F, name = "large text")
private fun SelectFolderFreeBooksPreview() {
  VoiceTheme {
    SelectFolder(
      onBack = {},
      onAdd = { _, _ -> },
      onConnectAudiobookshelf = {},
      onFolderPickerCancel = {},
      onHelpAnswer = {},
      onOpenLibriVox = {},
      onHelpSurvey = {},
      onFindFreeBooks = {},
      showAudioSeries = true,
      onAddRssFeed = {},
      origin = Origin.Onboarding,
    )
  }
}
