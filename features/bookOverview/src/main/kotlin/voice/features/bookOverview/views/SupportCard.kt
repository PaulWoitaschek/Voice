@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.bookOverview.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme

@Composable
internal fun SupportCard(
  hoursListened: Int,
  onClick: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.extraLargeIncreased,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
  ) {
    Column(Modifier.padding(24.dp)) {
      Icon(
        painter = painterResource(UiR.drawable.ic_format_quote),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(32.dp),
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text =
          pluralStringResource(
            StringsR.plurals.review_prompt_milestone_title,
            hoursListened,
            hoursListened,
          ),
        style = MaterialTheme.typography.titleLargeEmphasized,
        modifier = Modifier.semantics { heading() },
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = stringResource(StringsR.string.support_card_letter_message),
        style = MaterialTheme.typography.bodyLarge,
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = stringResource(StringsR.string.support_note_signature),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.End,
        modifier = Modifier.fillMaxWidth(),
      )
      Spacer(Modifier.height(16.dp))
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(onClick = onClick, shapes = ButtonDefaults.shapes()) {
          Icon(
            painter = painterResource(UiR.drawable.ic_emoji_food_beverage),
            contentDescription = null,
            modifier = Modifier.size(ButtonDefaults.IconSize),
          )
          Spacer(Modifier.width(ButtonDefaults.IconSpacing))
          Text(stringResource(StringsR.string.support_card_letter_action))
        }
        TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
          Text(stringResource(StringsR.string.library_survey_dismiss))
        }
      }
    }
  }
}

@Composable
@PreviewLightDark
private fun LetterCardPreview() {
  VoiceTheme {
    SupportCard(hoursListened = 42, onClick = {}, onDismiss = {})
  }
}
