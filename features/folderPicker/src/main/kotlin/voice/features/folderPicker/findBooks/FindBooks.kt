package voice.features.folderPicker.findBooks

import android.net.Uri
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.navigation3.runtime.NavEntry
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import kotlin.time.Duration.Companion.hours
import voice.core.common.rootGraphAs
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderType
import voice.core.strings.R as StringsR
import voice.core.ui.VoiceTheme
import voice.features.folderPicker.selectType.BookRow
import voice.features.folderPicker.selectType.FolderModeOption
import voice.features.folderPicker.selectType.FolderOptionsSheet
import voice.features.folderPicker.selectType.ReviewActions
import voice.features.folderPicker.selectType.ReviewHeader
import voice.features.folderPicker.selectType.ReviewItemModifier
import voice.features.folderPicker.selectType.ReviewScaffold
import voice.features.folderPicker.selectType.SelectFolderTypeViewState
import voice.features.folderPicker.selectType.examples
import voice.navigation.Destination
import voice.navigation.NavEntryProvider
import voice.navigation.Origin

@ContributesTo(AppScope::class)
interface FindBooksGraph {
  val findBooksViewModelFactory: FindBooksViewModel.Factory
}

@BindingContainer
@ContributesTo(AppScope::class)
object FindBooksProvider {

  @Provides
  @IntoSet
  fun findBooksNavEntryProvider(): NavEntryProvider<*> =
    NavEntryProvider<Destination.FindBooks> { key ->
      NavEntry(key) {
        FindBooks(uri = key.uri, origin = key.origin, added = key.added)
      }
    }
}

@Composable
private fun FindBooks(
  uri: Uri,
  origin: Origin,
  added: Boolean,
) {
  val context = LocalContext.current
  val viewModel =
    retain(uri.toString(), origin.name, added) {
      rootGraphAs<FindBooksGraph>()
        .findBooksViewModelFactory
        .create(
          uri = uri,
          origin = origin,
          documentFile = DocumentFile.fromTreeUri(context, uri)!!,
          added = added,
        )
    }
  FindBooks(
    viewState = viewModel.viewState(),
    onEntryClick = viewModel::onEntryClick,
    onContentSelect = viewModel::select,
    onParentJoin = viewModel::joinParent,
    onFolderOptionClick = viewModel::onFolderOptionClick,
    onSheetDismiss = viewModel::onSheetDismiss,
    onAddClick = viewModel::add,
    onBackClick = viewModel::onCloseClick,
  )
}

@Composable
private fun FindBooks(
  viewState: FindBooksViewState,
  onEntryClick: (FindBooksViewState.Entry) -> Unit,
  onContentSelect: (FolderContent) -> Unit,
  onParentJoin: () -> Unit,
  onFolderOptionClick: () -> Unit,
  onSheetDismiss: () -> Unit,
  onAddClick: () -> Unit,
  onBackClick: () -> Unit,
) {
  ReviewScaffold(
    onboarding = viewState.onboarding,
    onBackClick = onBackClick,
    actions = {
      ReviewActions(
        loading = viewState.loading,
        bookCount = viewState.bookCount,
        editing = viewState.editing,
        onAddClick = onAddClick,
        onChangeClick = null,
        onChooseAnotherFolder = onBackClick,
      )
    },
  ) { contentPadding ->
    Entries(
      contentPadding = contentPadding,
      viewState = viewState,
      onEntryClick = onEntryClick,
      onFolderOptionClick = onFolderOptionClick,
    )
  }
  val sheet = viewState.sheet
  if (sheet != null) {
    FolderOptionsSheet(folderName = sheet.folderName, onDismiss = onSheetDismiss) {
      FolderModeOption(
        title = stringResource(StringsR.string.folder_mode_single_option, sheet.folderName),
        summary = stringResource(StringsR.string.folder_mode_single_summary),
        bookCount = 1,
        folderType = FolderType.SingleFolder,
        selected = sheet.selected == FolderContent.Book,
        guessed = sheet.guessed == FolderContent.Book,
        onClick = { onContentSelect(FolderContent.Book) },
      )
      FolderModeOption(
        title = stringResource(StringsR.string.folder_mode_root_option, sheet.folderName),
        summary = examples(sheet.books),
        bookCount = sheet.books.size,
        folderType = FolderType.Root,
        selected = sheet.selected == FolderContent.Books,
        guessed = sheet.guessed == FolderContent.Books,
        onClick = { onContentSelect(FolderContent.Books) },
      )
      if (sheet.parentName != null) {
        FolderModeOption(
          title = stringResource(StringsR.string.folder_mode_single_option, sheet.parentName),
          summary = stringResource(StringsR.string.folder_mode_single_summary),
          bookCount = 1,
          folderType = FolderType.SingleFolder,
          selected = false,
          guessed = false,
          onClick = onParentJoin,
        )
      }
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Entries(
  contentPadding: PaddingValues,
  viewState: FindBooksViewState,
  onEntryClick: (FindBooksViewState.Entry) -> Unit,
  onFolderOptionClick: () -> Unit,
) {
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = contentPadding,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item(key = "header") {
      ReviewHeader(
        loading = viewState.loading,
        folderName = viewState.folderName,
        bookCount = viewState.bookCount,
        subtitle = stringResource(StringsR.string.folder_review_hint).takeIf { viewState.hint },
        modifier = ReviewItemModifier,
      )
    }
    if (viewState.loading) {
      item(key = "loading") {
        LoadingIndicator(Modifier.size(64.dp))
      }
    } else {
      itemsIndexed(viewState.entries) { index, entry ->
        val onClick = { onEntryClick(entry) }.takeIf { entry.folder != null }
        val modifier = ReviewItemModifier.padding(bottom = 2.dp)
        when (entry) {
          is FindBooksViewState.Book ->
            BookRow(
              book = entry.book,
              index = index,
              count = viewState.entries.size,
              onClick = onClick,
              modifier = modifier,
            )
          is FindBooksViewState.Series ->
            BookRow(
              book = entry.asBook(),
              index = index,
              count = viewState.entries.size,
              onClick = onClick,
              modifier = modifier,
              details = entry.details(),
            )
        }
      }
    }
    if (viewState.folderOption) {
      item(key = "folderOption") {
        TextButton(onClick = onFolderOptionClick, modifier = ReviewItemModifier) {
          Text(stringResource(StringsR.string.folder_mode_single_option, viewState.folderName))
        }
      }
    }
    item(key = "bottomSpace") {
      Spacer(Modifier.height(24.dp))
    }
  }
}

private fun FindBooksViewState.Series.asBook() =
  SelectFolderTypeViewState.Book(
    name = name,
    author = author,
    fileCount = 0,
    partCount = 0,
    possibleBookCount = 0,
  )

// "Series · Rowling · 2 books"
@Composable
private fun FindBooksViewState.Series.details(): String {
  return listOfNotNull(
      stringResource(StringsR.string.book_edit_series_label),
      author,
      pluralStringResource(StringsR.plurals.folder_mode_book_count, bookCount, bookCount),
    )
    .joinToString(separator = " · ")
}

@Preview
@Composable
private fun FindBooksPreview() {
  VoiceTheme {
    FindBooks(
      viewState =
        FindBooksViewState(
          folderName = "Audiobooks",
          loading = false,
          bookCount = 5,
          entries =
            listOf(
              FindBooksViewState.Book(
                book =
                  SelectFolderTypeViewState.Book(
                    name = "Mrs Dalloway",
                    author = "Woolf",
                    fileCount = 12,
                    partCount = 0,
                    possibleBookCount = 0,
                    duration = 7.hours,
                  ),
                folder = Uri.EMPTY,
              ),
              FindBooksViewState.Series(
                name = "Harry Potter",
                author = "Rowling",
                bookCount = 2,
                folder = Uri.EMPTY,
              ),
              FindBooksViewState.Book(
                book =
                  SelectFolderTypeViewState.Book(
                    name = "Die drei ???",
                    author = null,
                    fileCount = 160,
                    partCount = 0,
                    possibleBookCount = 0,
                    analyzing = true,
                  ),
                folder = Uri.EMPTY,
              ),
              FindBooksViewState.Series(
                name = "The Swarm",
                author = null,
                bookCount = 2,
                folder = Uri.EMPTY,
              ),
            ),
          sheet = null,
          hint = true,
          folderOption = true,
          editing = false,
          onboarding = true,
        ),
      onEntryClick = {},
      onContentSelect = {},
      onParentJoin = {},
      onFolderOptionClick = {},
      onSheetDismiss = {},
      onAddClick = {},
      onBackClick = {},
    )
  }
}
