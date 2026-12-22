@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package voice.features.folderPicker.rss

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import voice.core.common.rootGraphAs
import voice.core.freebooks.RssPreview
import voice.core.strings.R as StringsR
import voice.core.ui.CenteredContent
import voice.core.ui.OnboardingButton
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.navigation.Destination
import voice.navigation.NavEntryProvider

@BindingContainer
@ContributesTo(AppScope::class)
object AddRssFeedProvider {
  @Provides
  @IntoSet
  fun rssNavEntryProvider(): NavEntryProvider<*> =
    NavEntryProvider<Destination.AddRssFeed> { key ->
      NavEntry(key) {
        val model =
          retain(key) {
            rootGraphAs<AddRssFeedViewModel.Factory.Provider>().rssViewModelFactory.create(key)
          }
        AddRssFeed(model)
      }
    }
}

@Composable
internal fun AddRssFeed(model: AddRssFeedViewModel) {
  val result = model.result
  if (result is RssPreview.Ready) {
    RssReview(
      feed = result.feed,
      replacing = model.replacing,
      busy = model.busy,
      onSave = model::save,
      onBack = model::back,
    )
  } else {
    LinkInput(
      link = model.link,
      result = result,
      replacing = model.replacing,
      busy = model.busy,
      onLinkChange = model::edit,
      onSubmit = model::submit,
      onBack = model::back,
    )
  }
}

@Composable
internal fun RssTopBar(replacing: Boolean, onBack: () -> Unit) {
  TopAppBar(
    title = {
      Text(
        stringResource(
          if (replacing) StringsR.string.rss_replace_link else StringsR.string.rss_add,
        ),
      )
    },
    navigationIcon = {
      IconButton(onClick = onBack) {
        Icon(
          painter = painterResource(UiR.drawable.ic_arrow_back),
          contentDescription = stringResource(StringsR.string.common_action_back),
        )
      }
    },
  )
}

@Composable
private fun LinkInput(
  link: String,
  result: RssPreview?,
  replacing: Boolean,
  busy: Boolean,
  onLinkChange: (String) -> Unit,
  onSubmit: () -> Unit,
  onBack: () -> Unit,
) {
  val message =
    when (result) {
      RssPreview.InvalidLink -> StringsR.string.rss_invalid
      RssPreview.NoEpisodes -> StringsR.string.rss_no_episodes
      RssPreview.Unavailable -> StringsR.string.rss_unavailable
      is RssPreview.Existing -> StringsR.string.rss_existing
      else -> null
    }
  val focus = remember { FocusRequester() }
  LaunchedEffect(focus) { focus.requestFocus() }
  Scaffold(topBar = { RssTopBar(replacing, onBack) }) { padding ->
    CenteredContent(Modifier.fillMaxSize().padding(padding).imePadding()) { horizontal ->
      Column(
        modifier =
          Modifier.verticalScroll(rememberScrollState())
            .padding(horizontal = horizontal, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Text(
          text = stringResource(StringsR.string.rss_paste),
          style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = link,
          onValueChange = onLinkChange,
          enabled = !busy,
          singleLine = true,
          label = { Text(stringResource(StringsR.string.rss_link)) },
          isError = message != null && result !is RssPreview.Existing,
          supportingText =
            message?.let {
              {
                Text(
                  stringResource(it),
                  modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
              }
            },
          keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
          shape = MaterialTheme.shapes.large,
          modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        if (busy) {
          LoadingIndicator()
        } else {
          OnboardingButton(
            text =
              stringResource(
                when (result) {
                  RssPreview.Unavailable -> StringsR.string.free_books_error_retry
                  is RssPreview.Existing -> StringsR.string.rss_open
                  else -> StringsR.string.rss_preview
                },
              ),
            onClick = onSubmit,
            enabled = link.isNotBlank(),
          )
        }
      }
    }
  }
}

@PreviewLightDark
@Composable
private fun LinkInputPreview() {
  VoiceTheme {
    LinkInput("https://example.org/story.xml", null, replacing = false, busy = false, {}, {}, {})
  }
}
