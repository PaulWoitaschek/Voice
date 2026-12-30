package voice.core.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import voice.core.strings.R as StringsR

@Composable
fun LibraryNavigationBar(
  discoverSelected: Boolean,
  onSwitch: () -> Unit,
  modifier: Modifier = Modifier,
) {
  ShortNavigationBar(modifier = modifier) {
    ShortNavigationBarItem(
      selected = !discoverSelected,
      onClick = { if (discoverSelected) onSwitch() },
      icon = { Icon(painterResource(R.drawable.ic_library_books), contentDescription = null) },
      label = { Text(stringResource(StringsR.string.settings_library_title)) },
    )
    ShortNavigationBarItem(
      selected = discoverSelected,
      onClick = { if (!discoverSelected) onSwitch() },
      icon = { Icon(painterResource(R.drawable.ic_headphones), contentDescription = null) },
      label = { Text(stringResource(StringsR.string.audio_series_discover)) },
    )
  }
}
