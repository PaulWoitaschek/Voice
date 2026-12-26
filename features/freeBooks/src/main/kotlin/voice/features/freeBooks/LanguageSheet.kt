@file:OptIn(ExperimentalMaterial3Api::class)

package voice.features.freeBooks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import java.util.Locale
import voice.core.freebooks.FreeBookLanguage
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.core.ui.segmentedShape

@Composable
internal fun LanguageSheet(
  selected: FreeBookLanguage,
  onSelect: (FreeBookLanguage) -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss) {
    LanguageSheetContent(
      selected = selected,
      onSelect = { language ->
        onSelect(language)
        onDismiss()
      },
    )
  }
}

@Composable
internal fun LanguageSheetContent(
  selected: FreeBookLanguage,
  onSelect: (FreeBookLanguage) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier =
      modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .navigationBarsPadding()
        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
  ) {
    Text(
      text = stringResource(StringsR.string.free_books_language),
      style = MaterialTheme.typography.titleLarge,
      modifier = Modifier.padding(start = 8.dp, bottom = 16.dp).semantics { heading() },
    )
    Column(modifier = Modifier.selectableGroup()) {
      val languages = FreeBookLanguage.entries
      languages.forEachIndexed { index, language ->
        val isSelected = language == selected
        val shape = segmentedShape(index, languages.size)
        Surface(
          modifier =
            Modifier.fillMaxWidth()
              .padding(bottom = 2.dp)
              .clip(shape)
              .selectable(
                selected = isSelected,
                role = Role.RadioButton,
                onClick = { onSelect(language) },
              ),
          shape = shape,
          color =
            if (isSelected) {
              MaterialTheme.colorScheme.secondaryContainer
            } else {
              MaterialTheme.colorScheme.surfaceBright
            },
          contentColor =
            if (isSelected) {
              MaterialTheme.colorScheme.onSecondaryContainer
            } else {
              MaterialTheme.colorScheme.onSurface
            },
        ) {
          Row(
            modifier = Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = language.displayName(),
              style = MaterialTheme.typography.bodyLarge,
              modifier = Modifier.weight(1F),
            )
            if (isSelected) {
              Spacer(Modifier.width(8.dp))
              Icon(painter = painterResource(UiR.drawable.ic_check), contentDescription = null)
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun FreeBookLanguage.displayName(): String =
  displayName(LocalConfiguration.current.locales[0])

internal fun FreeBookLanguage.displayName(locale: Locale): String =
  Locale.forLanguageTag(code).getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }

@Composable
@Preview
private fun LanguageSheetPreview() {
  VoiceTheme {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
      LanguageSheetContent(
        selected = FreeBookLanguage.German,
        onSelect = {},
        modifier = Modifier.padding(top = 24.dp),
      )
    }
  }
}
