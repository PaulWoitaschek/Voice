@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package voice.features.folderPicker.rss

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import voice.core.freebooks.RssSource
import voice.core.strings.R as StringsR
import voice.core.ui.CenteredContent
import voice.core.ui.OnboardingButton
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.core.ui.segmentedShape
import voice.features.folderPicker.rss.AddRssFeedViewModel.Message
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
  BackHandler(onBack = model::back)
  val catalog = model.catalog
  when {
    catalog != null && !model.replacing ->
      Box(Modifier.fillMaxSize()) {
        RssReview(
          catalog = catalog,
          busy = model.busy,
          onBack = model::back,
          onRefresh = model::refresh,
          onOpenBook = model::openBook,
          onSave = model::save,
          appendTo = model.appendTo,
          onReplace = model::replaceLink.takeIf { catalog.sourceId != null },
        )
        val snackbars = remember { SnackbarHostState() }
        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        val changes = model.changes
        val message =
          when (model.message) {
            Message.SaveFailed -> stringResource(StringsR.string.rss_save_failed)
            Message.RefreshFailed -> stringResource(StringsR.string.rss_refresh_failed)
            Message.Saved -> stringResource(StringsR.string.bookmark_saved)
            null ->
              if (changes != null)
                stringResource(
                  StringsR.string.rss_changes,
                  changes.chapters,
                  changes.seasons,
                  changes.stories,
                )
              else null
          }
        LaunchedEffect(message) {
          if (message != null) {
            val _ = snackbars.showSnackbar(message)
            model.clearMessage()
          }
        }
      }
    model.enteringLink || model.replacing ->
      LinkInput(
        link = model.link,
        result = model.result,
        replacing = model.replacing,
        busy = model.busy,
        onLinkChange = model::edit,
        onSubmit =
          if (model.result is RssPreview.Ready) model::confirmReplacement else model::submit,
        onBack = model::back,
      )
    model.sources.isNotEmpty() ->
      SourceList(model.sources, model::openSource, model::addSource, model::back)
    else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
  }
}

@Composable
private fun SourceList(
  sources: List<RssSource>,
  onOpen: (String) -> Unit,
  onAdd: () -> Unit,
  onBack: () -> Unit,
) {
  Scaffold(topBar = { RssTopBar(stringResource(StringsR.string.rss_feeds), onBack) }) { padding ->
    CenteredContent(Modifier.fillMaxSize().padding(padding)) { horizontal ->
      LazyColumn(
        contentPadding = PaddingValues(horizontal = horizontal, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        itemsIndexed(sources, key = { _, source -> source.id }) { index, source ->
          Surface(
            onClick = { onOpen(source.id) },
            shape = segmentedShape(index, sources.size),
            color = MaterialTheme.colorScheme.surfaceContainer,
          ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
              Text(source.title, style = MaterialTheme.typography.titleMedium)
              source.author?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
          }
        }
        item {
          OnboardingButton(
            text = stringResource(StringsR.string.rss_add),
            leadingIcon = UiR.drawable.ic_rss_feed,
            onClick = onAdd,
            modifier = Modifier.padding(top = 20.dp),
          )
        }
      }
    }
  }
}

@Composable
private fun RssTopBar(title: String, onBack: () -> Unit) {
  TopAppBar(
    title = { Text(title) },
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
  val title =
    stringResource(if (replacing) StringsR.string.rss_replace_link else StringsR.string.rss_add)
  Scaffold(topBar = { RssTopBar(title, onBack) }) { padding ->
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
        if (result is RssPreview.Ready) {
          Text(result.feed.title, style = MaterialTheme.typography.titleLarge)
          result.feed.author?.let { Text(it) }
        }
        if (busy) {
          LoadingIndicator()
        } else {
          OnboardingButton(
            text =
              stringResource(
                when (result) {
                  RssPreview.Unavailable -> StringsR.string.free_books_error_retry
                  is RssPreview.Existing -> StringsR.string.rss_open
                  is RssPreview.Ready -> StringsR.string.rss_replace_link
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

@PreviewLightDark
@Composable
private fun SourceListPreview() {
  VoiceTheme {
    SourceList(
      listOf(
        RssSource("1", "MausHörspiel lang", "WDR"),
        RssSource("2", "Jane Eyre", "Charlotte Brontë"),
      ),
      {},
      {},
      {},
    )
  }
}
