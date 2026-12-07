@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.bookOverview.bottomSheet

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import voice.core.strings.R as StringsR

/** Asks before a book is split or a series is joined, as that loses what the listener set. */
@Composable
internal fun ConfirmAction(
  title: String,
  text: String,
  action: String,
  @DrawableRes icon: Int,
  onConfirm: () -> Unit,
  onCancel: () -> Unit,
) {
  Column(Modifier.fillMaxWidth()) {
    Text(
      text = title,
      style = MaterialTheme.typography.titleLarge,
      modifier = Modifier.padding(horizontal = 8.dp),
    )
    Spacer(Modifier.height(8.dp))
    Text(
      text = text,
      style = MaterialTheme.typography.bodyLarge,
      modifier = Modifier.padding(horizontal = 8.dp),
    )
    Spacer(Modifier.height(24.dp))
    Button(
      onClick = onConfirm,
      shapes = ButtonDefaults.shapes(),
      modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
    ) {
      Icon(
        painter = painterResource(icon),
        contentDescription = null,
        modifier = Modifier.size(ButtonDefaults.IconSize),
      )
      Spacer(Modifier.width(ButtonDefaults.IconSpacing))
      Text(action)
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
      onClick = onCancel,
      shapes = ButtonDefaults.shapes(),
      modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
    ) {
      Text(stringResource(StringsR.string.common_dialog_cancel))
    }
  }
}
