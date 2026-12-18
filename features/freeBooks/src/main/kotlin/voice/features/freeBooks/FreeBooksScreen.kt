@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package voice.features.freeBooks

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Tab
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
import voice.core.freebooks.FreeBookGenre
import voice.core.freebooks.FreeBookLanguage
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.navigation.Destination
import voice.navigation.NavEntryProvider
import voice.navigation.Origin

@BindingContainer
@ContributesTo(AppScope::class)
object FreeBooksProvider {

  @Provides
  @IntoSet
  fun freeBooksNavEntryProvider(): NavEntryProvider<*> =
    NavEntryProvider<Destination.FreeBooks> { key ->
      NavEntry(key) {
        FreeBooksScreen(origin = key.origin)
      }
    }
}

@Composable
fun FreeBooksScreen(origin: Origin) {
  val viewModel =
    retain(origin.name) {
      rootGraphAs<FreeBooksViewModel.Factory.Provider>().freeBooksViewModelFactory.create(origin)
    }
  LifecycleStartEffect(viewModel) { onStopOrDispose { viewModel.onStop() } }
  FreeBooks(
    viewState = viewModel.viewState(),
    query = viewModel.query,
    onBack = viewModel::onBack,
    onLanguageSelect = viewModel::onLanguageSelect,
    onTabSelect = viewModel::onTabSelect,
    onGenreSelect = viewModel::onGenreSelect,
    onBookClick = viewModel::onBookClick,
    onRetry = viewModel::onRetry,
    onLoadMore = viewModel::onLoadMore,
    onDetailRetry = viewModel::onDetailRetry,
    onAdd = viewModel::onAdd,
    onSampleClick = viewModel::onSampleClick,
    onSheetDismiss = viewModel::onSheetDismiss,
  )
}

@Composable
internal fun FreeBooks(
  viewState: FreeBooksViewState,
  query: TextFieldState,
  onBack: () -> Unit,
  onLanguageSelect: (FreeBookLanguage) -> Unit,
  onTabSelect: (FreeBooksTab) -> Unit,
  onGenreSelect: (FreeBookGenre?) -> Unit,
  onBookClick: (String) -> Unit,
  onRetry: () -> Unit,
  onLoadMore: () -> Unit,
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
        title = { Text(stringResource(StringsR.string.free_books_title)) },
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
      Row(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FreeBooksSearchField(
          query = query,
          onSearch = { keyboard?.hide() },
          modifier = Modifier.weight(1F),
        )
        val language = viewState.language
        if (language != null) {
          Spacer(Modifier.width(8.dp))
          LanguageChip(language = language, onClick = { showLanguages = true })
        }
      }
      Tabs(selected = viewState.tab, onSelect = onTabSelect)
      Text(
        text =
          stringResource(
            when (viewState.tab) {
              FreeBooksTab.Series -> StringsR.string.free_books_series_subtitle
              FreeBooksTab.Audiobooks -> StringsR.string.free_books_subtitle
            },
          ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
      )
      if (viewState.tab == FreeBooksTab.Audiobooks) {
        GenreChips(selected = viewState.genre, onSelect = onGenreSelect)
      }
      FreeBooksContent(
        content = viewState.content,
        tab = viewState.tab,
        onBookClick = { identifier ->
          keyboard?.hide()
          onBookClick(identifier)
        },
        onRetry = onRetry,
        onLoadMore = onLoadMore,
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
private fun Tabs(
  selected: FreeBooksTab,
  onSelect: (FreeBooksTab) -> Unit,
) {
  PrimaryTabRow(
    selectedTabIndex = selected.ordinal,
    containerColor = Color.Transparent,
  ) {
    FreeBooksTab.entries.forEach { tab ->
      Tab(
        selected = tab == selected,
        onClick = { onSelect(tab) },
        text = {
          Text(
            text =
              stringResource(
                when (tab) {
                  FreeBooksTab.Series -> StringsR.string.free_books_tab_series
                  FreeBooksTab.Audiobooks -> StringsR.string.free_books_tab_audiobooks
                },
              ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
      )
    }
  }
}

@Composable
private fun GenreChips(
  selected: FreeBookGenre?,
  onSelect: (FreeBookGenre?) -> Unit,
) {
  Row(
    modifier =
      Modifier.horizontalScroll(rememberScrollState())
        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    FreeBookGenre.entries.forEach { genre ->
      FilterChip(
        selected = genre == selected,
        // ux: a second tap on the genre shows all books again
        onClick = { onSelect(genre.takeUnless { it == selected }) },
        label = { Text(genre.displayName()) },
      )
    }
  }
}

@Composable
internal fun FreeBookGenre.displayName(): String =
  stringResource(
    when (this) {
      FreeBookGenre.Mystery -> StringsR.string.free_books_genre_mystery
      FreeBookGenre.Adventure -> StringsR.string.free_books_genre_adventure
      FreeBookGenre.Romance -> StringsR.string.free_books_genre_romance
      FreeBookGenre.Children -> StringsR.string.free_books_genre_children
      FreeBookGenre.ScienceFiction -> StringsR.string.free_books_genre_science_fiction
      FreeBookGenre.Horror -> StringsR.string.free_books_genre_horror
      FreeBookGenre.Humor -> StringsR.string.free_books_genre_humor
    },
  )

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
      "Alice's Adventures in Wonderland" to "Lewis Carroll",
      "The Adventures of Sherlock Holmes" to "Arthur Conan Doyle",
      "The Adventures of Tom Sawyer" to "Mark Twain",
      "Moby Dick" to "Herman Melville",
      "Dracula" to "Bram Stoker",
      "Pride and Prejudice" to "Jane Austen",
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
private fun FreeBooksPreview(
  content: FreeBooksContent,
  tab: FreeBooksTab = FreeBooksTab.Audiobooks,
) {
  VoiceTheme {
    FreeBooks(
      viewState =
        FreeBooksViewState(
          language = FreeBookLanguage.English,
          content = content,
          sheet = null,
          tab = tab,
        ),
      query = TextFieldState(),
      onBack = {},
      onLanguageSelect = {},
      onTabSelect = {},
      onGenreSelect = {},
      onBookClick = {},
      onRetry = {},
      onLoadMore = {},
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
@Preview(device = "spec:width=891dp,height=411dp", name = "landscape")
private fun FreeBooksBooksPreview() {
  FreeBooksPreview(FreeBooksContent.Books(previewBooks, FreeBooksContent.More.Loading))
}

@Composable
@PreviewLightDark
@Preview(fontScale = 2F, name = "large text")
private fun FreeBooksSeriesPreview() {
  FreeBooksPreview(
    content = FreeBooksContent.Books(previewBooks, FreeBooksContent.More.None),
    tab = FreeBooksTab.Series,
  )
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
