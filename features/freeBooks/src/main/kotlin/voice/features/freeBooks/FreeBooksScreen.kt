@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package voice.features.freeBooks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.navigation3.runtime.NavEntry
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import voice.core.common.rootGraphAs
import voice.core.freebooks.FreeBookLanguage
import voice.core.freebooks.RssSource
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.navigation.Destination
import voice.navigation.NavEntryProvider

@BindingContainer
@ContributesTo(AppScope::class)
object FreeBooksProvider {

  @Provides
  @IntoSet
  fun freeBooksNavEntryProvider(): NavEntryProvider<*> =
    NavEntryProvider<Destination.FreeBooks> { key ->
      NavEntry(key) {
        FreeBooksScreen(key)
      }
    }
}

@Composable
private fun FreeBooksScreen(destination: Destination.FreeBooks) {
  val viewModel =
    retain(destination) {
      rootGraphAs<FreeBooksViewModel.Factory.Provider>()
        .freeBooksViewModelFactory
        .create(destination)
    }
  LifecycleStartEffect(viewModel) { onStopOrDispose { viewModel.onStop() } }
  FreeBooks(
    viewState = viewModel.viewState(),
    withSources = destination.withSources,
    query = viewModel.query,
    onBack = viewModel::onBack,
    onFeedClick = viewModel::onFeedClick,
    onLanguageSelect = viewModel::onLanguageSelect,
    onBookClick = viewModel::onBookClick,
    onRetry = viewModel::onRetry,
    onDetailRetry = viewModel::onDetailRetry,
    onAdd = viewModel::onAdd,
    onSampleClick = viewModel::onSampleClick,
    onSheetDismiss = viewModel::onSheetDismiss,
  )
}

@Composable
internal fun FreeBooks(
  viewState: FreeBooksViewState,
  withSources: Boolean,
  query: TextFieldState,
  onBack: () -> Unit,
  onFeedClick: (String?) -> Unit,
  onLanguageSelect: (FreeBookLanguage) -> Unit,
  onBookClick: (String) -> Unit,
  onRetry: () -> Unit,
  onDetailRetry: () -> Unit,
  onAdd: () -> Unit,
  onSampleClick: () -> Unit,
  onSheetDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var showLanguages by rememberSaveable { mutableStateOf(false) }
  val keyboard = LocalSoftwareKeyboardController.current
  Scaffold(
    modifier = modifier,
    topBar = {
      TopAppBar(
        title = {
          Text(
            stringResource(
              if (withSources) StringsR.string.audio_series_title
              else StringsR.string.free_books_title,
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
    },
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
  ) { contentPadding ->
    val layoutDirection = LocalLayoutDirection.current
    Column(
      Modifier.fillMaxSize()
        .padding(
          start = contentPadding.calculateStartPadding(layoutDirection),
          top = contentPadding.calculateTopPadding(),
          end = contentPadding.calculateEndPadding(layoutDirection),
        ),
    ) {
      val catalogHeader: @Composable () -> Unit = {
        CatalogHeader(
          query = query,
          language = viewState.language,
          onSearch = { keyboard?.hide() },
          onLanguageClick = { showLanguages = true },
          withSources = withSources,
        )
      }
      if (!withSources && viewState.content != null) catalogHeader()
      FreeBooksContent(
        content = viewState.content ?: FreeBooksContent.Loading,
        sources = viewState.sources,
        onFeedClick = onFeedClick,
        catalogHeader = catalogHeader,
        onBookClick = { identifier ->
          keyboard?.hide()
          onBookClick(identifier)
        },
        onRetry = onRetry,
      )
    }
  }
  val language = viewState.language
  if (showLanguages && language != null) {
    LanguageSheet(
      selected = language,
      onSelect = onLanguageSelect,
      onDismiss = { showLanguages = false },
    )
  }
  val sheet = viewState.sheet
  if (sheet != null) {
    FreeBookSheet(
      viewState = sheet,
      onAdd = onAdd,
      onSampleClick = onSampleClick,
      onRetry = onDetailRetry,
      onDismiss = onSheetDismiss,
    )
  }
}

@Composable
private fun CatalogHeader(
  query: TextFieldState,
  language: FreeBookLanguage?,
  onSearch: () -> Unit,
  onLanguageClick: () -> Unit,
  withSources: Boolean,
) {
  Column(Modifier.padding(horizontal = if (withSources) 0.dp else 16.dp)) {
    if (withSources) {
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          stringResource(StringsR.string.free_books_title),
          style = MaterialTheme.typography.titleLarge,
          modifier = Modifier.padding(end = 8.dp).semantics { heading() },
        )
        if (language != null) LanguageChip(language = language, onClick = onLanguageClick)
      }
    } else {
      Row(
        modifier = Modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FreeBooksSearchField(query = query, onSearch = onSearch, modifier = Modifier.weight(1F))
        if (language != null) {
          Spacer(Modifier.width(8.dp))
          LanguageChip(language = language, onClick = onLanguageClick)
        }
      }
    }
    Text(
      text = stringResource(StringsR.string.free_books_series_subtitle),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier =
        if (withSources) Modifier.padding(bottom = 16.dp) else Modifier.padding(vertical = 8.dp),
    )
    if (withSources) {
      FreeBooksSearchField(query = query, onSearch = onSearch, modifier = Modifier.fillMaxWidth())
    }
  }
}

@Composable
private fun FreeBooksSearchField(
  query: TextFieldState,
  onSearch: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
  SearchBarDefaults.InputField(
    textFieldState = query,
    // ux: the field is always ready to type in, so it never collapses
    searchBarState = rememberSearchBarState(initialValue = SearchBarValue.Expanded),
    onSearch = { onSearch() },
    modifier = modifier,
    placeholder = {
      Text(
        text = stringResource(StringsR.string.free_books_search_hint),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    },
    leadingIcon = {
      Icon(painter = painterResource(UiR.drawable.ic_search), contentDescription = null)
    },
    trailingIcon =
      if (query.text.isNotEmpty()) {
        {
          IconButton(onClick = { query.clearText() }) {
            Icon(
              painter = painterResource(UiR.drawable.ic_close),
              contentDescription = stringResource(StringsR.string.library_search_clear),
            )
          }
        }
      } else {
        null
      },
    shape = SearchBarDefaults.inputFieldShape,
    colors =
      SearchBarDefaults.inputFieldColors(
        focusedContainerColor = containerColor,
        unfocusedContainerColor = containerColor,
      ),
  )
}

@Composable
private fun LanguageChip(
  language: FreeBookLanguage,
  onClick: () -> Unit,
) {
  val name = language.displayName()
  val description = stringResource(StringsR.string.free_books_language) + ", " + name
  FilterChip(
    selected = false,
    onClick = onClick,
    label = { Text(name) },
    trailingIcon = {
      Icon(
        painter = painterResource(UiR.drawable.ic_arrow_drop_down),
        contentDescription = null,
        modifier = Modifier.size(FilterChipDefaults.IconSize),
      )
    },
    modifier = Modifier.semantics { contentDescription = description },
  )
}

private val previewBooks =
  listOf(
      "Blackout" to "QCODE & Endeavor Content",
      "Deadly Manners" to "The Paragon Collective",
      "ars PARADOXICA" to "ars PARADOXICA",
      "Honeymoon for One" to "RomComPods",
      "Bridgewater" to "iHeartPodcasts and Grim & Mild",
      "Mina and Lucy's Guide to Slaying Dracula" to "GZM Shows",
    )
    .mapIndexed { index, (title, author) ->
      FreeBookViewState(
        identifier = title,
        title = title,
        author = author,
        cover = "",
        inLibrary = index == 1,
      )
    }

@Composable
private fun FreeBooksPreview(content: FreeBooksContent, sources: List<RssSource>? = null) {
  VoiceTheme {
    FreeBooks(
      withSources = sources != null,
      viewState =
        FreeBooksViewState(
          language = FreeBookLanguage.English,
          content = content,
          sources = sources,
          sheet = null,
        ),
      query = TextFieldState(),
      onBack = {},
      onFeedClick = {},
      onLanguageSelect = {},
      onBookClick = {},
      onRetry = {},
      onDetailRetry = {},
      onAdd = {},
      onSampleClick = {},
      onSheetDismiss = {},
    )
  }
}

@Composable
@PreviewLightDark
@Preview(fontScale = 2F, name = "large text")
private fun AudioSeriesPreview() {
  FreeBooksPreview(
    FreeBooksContent.Books(previewBooks),
    listOf(RssSource("first", "MausHörspiel lang", "WDR", 2)),
  )
}

@Composable
@PreviewLightDark
@Preview(fontScale = 2F, name = "large text")
@Preview(device = "spec:width=891dp,height=411dp", name = "landscape")
private fun FreeBooksSeriesPreview() {
  FreeBooksPreview(FreeBooksContent.Books(previewBooks))
}

@Composable
@Preview
private fun FreeBooksLoadingPreview() {
  FreeBooksPreview(FreeBooksContent.Loading)
}

@Composable
@Preview
private fun FreeBooksErrorPreview() {
  FreeBooksPreview(FreeBooksContent.Error)
}

@Composable
@Preview
private fun FreeBooksEmptyPreview() {
  FreeBooksPreview(FreeBooksContent.Empty("qwertz"))
}
