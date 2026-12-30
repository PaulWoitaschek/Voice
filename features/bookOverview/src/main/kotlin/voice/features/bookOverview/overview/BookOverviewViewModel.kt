package voice.features.bookOverview.overview

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.ServerLibrary
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.category
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderType
import voice.core.data.isStreamed
import voice.core.data.nextInSeries
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.documentfile.nameWithoutExtension
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.FreeBooksExperiment
import voice.core.freebooks.RssAddition
import voice.core.freebooks.RssAdditions
import voice.core.freebooks.RssFeedsFeatureFlag
import voice.core.kioskmode.DemoAudiobook
import voice.core.kioskmode.KioskModeDemoData
import voice.core.kioskmode.KioskModeFeatureFlag
import voice.core.logging.api.Logger
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlayerController
import voice.core.playback.overlay
import voice.core.playback.playstate.PlayStateManager
import voice.core.scanner.DeviceHasStoragePermissionBug
import voice.core.scanner.MediaScanTrigger
import voice.core.ui.GridCount
import voice.core.ui.GridMode
import voice.core.ui.GridModeStore
import voice.features.bookOverview.di.BookOverviewScope
import voice.features.bookOverview.editBook.nameSuggestions
import voice.features.bookOverview.freeBooks.LibraryFreeBooks
import voice.features.bookOverview.freeBooks.RemovedFreeBook
import voice.features.bookOverview.hideBook.BookHider
import voice.features.bookOverview.hideBook.HiddenBooks
import voice.features.bookOverview.select.BookField
import voice.features.bookOverview.select.BookSelectionRequests
import voice.features.bookOverview.select.BooksEdited
import voice.features.bookOverview.select.SelectedBooksEditor
import voice.features.bookOverview.select.SelectionEditViewState
import voice.features.bookOverview.select.SelectionViewState
import voice.features.bookOverview.select.of
import voice.features.bookOverview.stats.WeekListening
import voice.features.bookOverview.support.SupportCard
import voice.features.bookOverview.support.SupportCardOffer
import voice.features.bookOverview.survey.Survey
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@SingleIn(BookOverviewScope::class)
@Inject
class BookOverviewViewModel(
  private val repo: BookRepository,
  private val mediaScanner: MediaScanTrigger,
  private val playStateManager: PlayStateManager,
  private val playerController: PlayerController,
  private val currentBookStoreDataStore: CurrentBookStore,
  private val gridModeStore: GridModeStore,
  private val gridCount: GridCount,
  private val navigator: Navigator,
  private val deviceHasStoragePermissionBug: DeviceHasStoragePermissionBug,
  private val kioskModeFeatureFlag: KioskModeFeatureFlag,
  private val dispatcherProvider: DispatcherProvider,
  private val serverAccount: ServerAccount,
  private val serverLibrary: ServerLibrary,
  private val serverDownloads: ServerDownloads,
  private val audiobookFolders: AudiobookFolders,
  private val emptyLibraryTracker: EmptyLibraryTracker,
  private val survey: Survey,
  private val showHiddenBooksStore: ShowHiddenBooksStore,
  private val libraryGroupingStore: LibraryGroupingStore,
  private val showNotDownloadedBooksStore: ShowNotDownloadedBooksStore,
  private val hiddenSourcesStore: HiddenSourcesStore,
  private val bookHider: BookHider,
  private val bookSelectionRequests: BookSelectionRequests,
  private val selectedBooksEditor: SelectedBooksEditor,
  private val weekListening: WeekListening,
  private val supportCard: SupportCard,
  private val freeBooks: LibraryFreeBooks,
  private val freeBookLibrary: FreeBookLibrary,
  rssAdditions: RssAdditions,
  private val freeBooksExperiment: FreeBooksExperiment,
  private val rssFeeds: RssFeedsFeatureFlag,
) {

  private val scope = MainScope(dispatcherProvider)
  private var selection by mutableStateOf<Set<BookId>?>(null)
  private var selectionEdit by mutableStateOf<SelectionEditViewState?>(null)

  private var shownBookIds: Set<BookId> = emptySet()

  internal val hiddenBooks: Flow<HiddenBooks>
    get() = bookHider.hidden

  internal val removedFreeBooks: Flow<RemovedFreeBook>
    get() = freeBooks.removed

  internal val addedBooks = rssAdditions.additions

  internal val selectionRequests: Flow<List<BookId>>
    get() = bookSelectionRequests.requests

  internal val booksEdited: SharedFlow<BooksEdited>
    field = MutableSharedFlow<BooksEdited>(extraBufferCapacity = 1)

  fun attach() {
    mediaScanner.scan()
    serverLibrary.sync()
  }

  @Composable
  internal fun state(): BookOverviewViewState {
    val kioskMode = remember { kioskModeFeatureFlag.get() }
    if (kioskMode) return kioskModeState()

    val playState = remember {
      playStateManager.playStateFlow
    }
      .collectAsState(initial = PlayStateManager.PlayState.Paused)
      .value
    val hasStoragePermissionBug = remember {
      deviceHasStoragePermissionBug.hasBug
    }
      .collectAsState()
      .value
    // ux: Everything shown on the first frame stays loading until known, so the library never shows
    // a half loaded state (e.g. no hero card, or top bar icons that disappear again).
    val library = remember { library() }.collectAsStateWithLifecycle(initialValue = null).value
    val currentBook = remember {
      currentBookStoreDataStore.data.map(::CurrentBook)
    }
      .collectAsState(initial = null)
      .value
    val scanning = remember { mediaScanner.scannerActive }.collectAsState(initial = false).value
    val connection = remember { serverAccount.connection }.collectAsState(initial = null).value
    val syncing = remember { serverLibrary.syncing }.collectAsState(initial = false).value
    val scannerActive = scanning || syncing
    val serverStates = rememberServerBookStates(serverLibrary, serverDownloads)
    val downloadStates = serverStates.downloads
    val gridMode = remember { gridModeStore.data }.collectAsState(initial = null).value
    val hasFoldersWithoutAccess = remember {
      audiobookFolders.withoutAccess().map { folders -> folders.values.any { it.isNotEmpty() } }
    }
      .collectAsState(initial = null)
      .value
    val hasFolders = remember {
      audiobookFolders.all().map { folders -> folders.values.any { it.isNotEmpty() } }
    }
      .collectAsState(initial = null)
      .value
    val hasFreeBooks = remember { freeBookLibrary.hasBooks }.collectAsState(initial = null).value
    val showAudioSeries = remember { rssFeeds.flow }.collectAsState(initial = null).value?.value
    val inFreeBooksTest = remember {
      freeBooksExperiment.inTestGroup
    }
      .collectAsState(initial = null)
      .value
    val hasSurvey = remember {
      survey.url().map { it != null }
    }
      .collectAsState(initial = null)
      .value
    val supportCardOffer = remember {
      supportCard.offer()
    }
      .collectAsState(initial = null)
      .value
    val showHiddenBooks = remember {
      showHiddenBooksStore.data
    }
      .collectAsState(initial = null)
      .value
    val showNotDownloadedBooks = remember {
      showNotDownloadedBooksStore.data
    }
      .collectAsState(initial = null)
      .value
    val grouping = remember { libraryGroupingStore.data }.collectAsState(initial = null).value
    // ux: not loaded yet shows like no time, so the library doesn't wait for it
    val listenedThisWeek = remember {
      weekListening.listened()
    }
      .collectAsState(initial = null)
      .value
    if (
      library == null ||
        currentBook == null ||
        gridMode == null ||
        hasFoldersWithoutAccess == null ||
        hasFolders == null ||
        hasFreeBooks == null ||
        inFreeBooksTest == null ||
        showAudioSeries == null ||
        hasSurvey == null ||
        supportCardOffer == null ||
        showHiddenBooks == null ||
        showNotDownloadedBooks == null ||
        grouping == null ||
        // ux: streamed books would pop in and out of the library while their downloads load
        (downloadStates == null && library.books.any { it.id.isStreamed })
    ) {
      return BookOverviewViewState.Loading
    }
    // product: the current book stays, so the library keeps its controls while it plays
    fun Book.notDownloaded() =
      id.isStreamed &&
        id != currentBook.id &&
        downloadStates?.get(id) !is BookDownloadState.Downloaded
    fun Book.passesHiddenFilter() = showHiddenBooks || !custom.hidden
    fun Book.passesNotDownloadedFilter() = showNotDownloadedBooks || !notDownloaded()
    // product: each count is what its switch changes, with the other switch as it is
    val hiddenBookCount =
      library.shownBooks.count { it.custom.hidden && it.passesNotDownloadedFilter() }
    val notDownloadedBookCount =
      library.shownBooks.count { it.notDownloaded() && it.passesHiddenFilter() }
    val books =
      remember(
        library,
        downloadStates,
        currentBook,
        showHiddenBooks,
        showNotDownloadedBooks,
      ) {
        library.shownBooks.filter { it.passesHiddenFilter() && it.passesNotDownloadedFilter() }
      }
    // guard: a deleted book can stay the current one
    val currentBookId = currentBook.id?.takeIf { id -> books.any { it.id == id } }
    val bookIds = remember(books) { books.mapTo(mutableSetOf()) { it.id } }
    SideEffect { shownBookIds = bookIds }
    // product: books that leave the library, like hidden ones, leave the selection too, so they
    // don't come back selected
    val selected = selection?.intersect(bookIds)?.takeIf { it.isNotEmpty() }
    LaunchedEffect(bookIds, selection) {
      selection = selection?.intersect(bookIds)?.takeIf { it.isNotEmpty() }
    }

    // product: with every book hidden, the folders still have books, so there's nothing to add
    val showEmptyLibrary = !hasStoragePermissionBug && !scannerActive && library.books.isEmpty()
    // product: with a folder, the listener has books of their own to look for first
    val showFreeBooksStart = showEmptyLibrary && inFreeBooksTest && !hasFolders
    LaunchedEffect(showEmptyLibrary) {
      if (showEmptyLibrary) emptyLibraryTracker.track()
    }

    // product: adding books comes first
    val showSurveyCard = hasSurvey && !showEmptyLibrary
    val supportCardHours =
      (supportCardOffer as? SupportCardOffer.Now)?.hoursListened?.takeIf {
        !showEmptyLibrary && !showSurveyCard
      }
    val showSupportCard = supportCardHours != null
    LaunchedEffect(showSupportCard) {
      if (showSupportCard) supportCard.shown()
    }

    val layoutMode =
      when (gridMode) {
        GridMode.LIST -> BookOverviewLayoutMode.List
        GridMode.GRID -> BookOverviewLayoutMode.Grid
        GridMode.FOLLOW_DEVICE ->
          if (gridCount.useGridAsDefault()) {
            BookOverviewLayoutMode.Grid
          } else {
            BookOverviewLayoutMode.List
          }
      }

    val livePlaybackState: State<LivePlaybackState?> =
      if (currentBookId != null) {
        remember(currentBookId) {
            playerController.livePlaybackStateFlow(currentBookId)
          }
          .collectAsStateWithLifecycle(null)
      } else {
        remember { mutableStateOf(null) }
      }

    @Composable
    fun Book.itemState() =
      itemViewState(
        currentBookId = currentBookId,
        livePlaybackState = { livePlaybackState.value },
        unavailable = id in serverStates.unavailable,
        download = downloadStates?.get(id).badge(),
      )

    val currentBookItem = currentBookId?.let { id -> books.find { it.id == id } }
    // mirror: from all books, so the library offers the same book as [BookPlayViewModel], also
    // once the completed book is hidden
    val upNext =
      remember(library.books, currentBook.id, playState) {
        library.books
          .find { it.id == currentBook.id }
          ?.takeIf {
            it.category == BookCategory.FINISHED &&
              playState != PlayStateManager.PlayState.Playing(it.id)
          }
          ?.let(library.books::nextInSeries)
      }
    val heroBook = upNext ?: currentBookItem
    val entries =
      remember(books, library.books, heroBook?.id) {
        // product: the Continue listening card shows it
        libraryEntries(books, library.books).mapValues { (_, entries) ->
          entries.filterNot { it is LibraryEntry.Single && it.book.id == heroBook?.id }
        }
      }
    val authors =
      remember(entries, grouping) {
        if (grouping == LibraryGrouping.Author) entries.groupedByAuthor() else emptyMap()
      }
    val inProgressCount = remember(books) { books.count { it.category == BookCategory.CURRENT } }
    return BookOverviewViewState(
      layoutMode = layoutMode,
      sections =
        entries
          .mapValues { (category, entries) ->
            authors[category]?.map { LibraryItem.Author(it.toEntryViewState(category)) }
              ?: entries.map { entry ->
                when (entry) {
                  is LibraryEntry.Single -> LibraryItem.Book(entry.book.id, entry.book.itemState())
                  is LibraryEntry.Stack -> LibraryItem.Series(entry.series.toStackViewState())
                }
              }
          }
          .filterValues { it.isNotEmpty() },
      hero = heroBook?.itemState(),
      upNext = upNext != null,
      inProgressCount = inProgressCount,
      currentBookId = currentBookId,
      playButtonState =
        if (playState is PlayStateManager.PlayState.Playing) {
            BookOverviewViewState.PlayButtonState.Playing
          } else {
            BookOverviewViewState.PlayButtonState.Paused
          }
          .takeIf { heroBook != null },
      showEmptyLibrary = showEmptyLibrary,
      showSearchIcon = library.books.isNotEmpty(),
      showFilterIcon = library.books.isNotEmpty(),
      isLoading = scannerActive,
      showSignInToSync = connection?.needsLogin == true,
      showStoragePermissionBugCard = hasStoragePermissionBug,
      showSurveyCard = showSurveyCard,
      showFolderAccessBadge = hasFoldersWithoutAccess,
      hiddenBookCount = hiddenBookCount,
      showHiddenBooks = showHiddenBooks,
      notDownloadedBookCount = notDownloadedBookCount,
      showNotDownloadedBooks = showNotDownloadedBooks,
      sources = library.sources,
      grouping = grouping,
      selection =
        selected?.let { ids ->
          SelectionViewState(
            ids = ids,
            allSelected = ids.size == bookIds.size,
            allHidden = books.all { it.id !in ids || it.custom.hidden },
          )
        },
      selectionEdit = selectionEdit,
      listenedThisWeek = listenedThisWeek,
      supportCardHours = supportCardHours,
      showFreeBooksStart = showFreeBooksStart,
      showAudioSeries = showAudioSeries,
      showFindMoreFreeBooks =
        !showAudioSeries && (hasFreeBooks || (inFreeBooksTest && !showFreeBooksStart)),
    )
  }

  private fun library(): Flow<SourcedLibrary> {
    return combine(repo.flow(), sources(), hiddenSourcesStore.data) { books, sources, storedHidden
        ->
        if (sources.size < 2) return@combine SourcedLibrary(books, books, emptyList())
        val folders = sources.mapNotNull { (source) ->
          (source as? LibrarySource.Folder)?.uri?.toUri()
        }
        val sourceOf = books.associate { it.id to it.source(folders) }
        // product: a book whose source has no chip, like one from a removed library, always shows
        val hidden =
          sources.map { (source) -> source }.filterTo(mutableSetOf()) { it in storedHidden }
        SourcedLibrary(
          books = books,
          shownBooks = books.filter { sourceOf[it.id] !in hidden },
          sources =
            sources.map { (source, name) ->
              LibrarySourceViewState(
                source = source,
                name = name,
                shown = source !in hidden,
              )
            },
        )
      }
      .flowOn(dispatcherProvider.io)
  }

  private fun sources(): Flow<List<Pair<LibrarySource, String>>> {
    return combine(audiobookFolders.all(), serverLibrary.libraries, freeBookLibrary.rssSources) {
      folders,
      libraries,
      feeds ->
      // product: a book that is a folder or a file of its own can be hidden on its own
      val sourceFolders =
        listOf(FolderType.Root, FolderType.Author, FolderType.Auto).flatMap {
          folders[it].orEmpty()
        }
      sourceFolders
        .map { LibrarySource.Folder(it.uri.toString()) to it.documentFile.nameWithoutExtension() }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second }) +
        libraries.map { LibrarySource.ServerLibrary(it.id) to it.name } +
        feeds.map { (id, name) -> LibrarySource.RssFeed(id) to name }
    }
  }

  private fun kioskModeState(): BookOverviewViewState {
    return BookOverviewViewState(
      layoutMode = BookOverviewLayoutMode.List,
      sections =
        mapOf(
          BookCategory.CURRENT to
            KioskModeDemoData.demoAudiobooks
              .filter { it.id != KioskModeDemoData.currentlyPlaying.id }
              .map { book -> LibraryItem.Book(book.id, mutableStateOf(book.toItemViewState())) },
        ),
      hero = mutableStateOf(KioskModeDemoData.currentlyPlaying.toItemViewState()),
      inProgressCount = KioskModeDemoData.demoAudiobooks.size,
      currentBookId = KioskModeDemoData.currentlyPlaying.id,
      playButtonState = BookOverviewViewState.PlayButtonState.Paused,
      showEmptyLibrary = false,
      showSearchIcon = true,
      isLoading = false,
      showStoragePermissionBugCard = false,
      showSurveyCard = false,
      showFolderAccessBadge = false,
    )
  }

  fun onSettingsClick() {
    navigator.goTo(Destination.Settings)
  }

  fun onSignInToSync() {
    navigator.goTo(Destination.AudiobookshelfLogin(Origin.Default, renew = true))
  }

  fun onListeningClick() {
    navigator.goTo(Destination.ListeningStats)
  }

  fun onSearchClick() {
    navigator.goTo(Destination.LibrarySearch)
  }

  fun onBookClick(id: BookId) {
    navigator.goTo(Destination.Playback(id))
  }

  internal fun onOpenAddition(added: RssAddition) {
    val series = added.series
    if (series != null) onSeriesClick(series) else onBookClick(added.bookId)
  }

  fun onBookLongClick(id: BookId) {
    navigator.goTo(Destination.BookActions(id))
  }

  fun onSeriesClick(name: String) {
    navigator.goTo(Destination.Series(name))
  }

  fun onSeriesLongClick(name: String) {
    navigator.goTo(Destination.SeriesActions(name))
  }

  fun onAuthorClick(name: String?) {
    navigator.goTo(Destination.Author(name))
  }

  fun onAuthorLongClick(author: AuthorEntryViewState) {
    navigator.goTo(Destination.AuthorActions(author.name, author.bookIds))
  }

  fun onGroupingChange(grouping: LibraryGrouping) {
    scope.launch {
      libraryGroupingStore.updateData { grouping }
    }
  }

  fun onShowHiddenBooksChange(show: Boolean) {
    scope.launch {
      showHiddenBooksStore.updateData { show }
    }
  }

  fun onShowNotDownloadedBooksChange(show: Boolean) {
    scope.launch {
      showNotDownloadedBooksStore.updateData { show }
    }
  }

  fun onSourceChange(
    source: LibrarySource,
    show: Boolean,
  ) {
    scope.launch {
      hiddenSourcesStore.updateData { hidden -> if (show) hidden - source else hidden + source }
    }
  }

  internal fun onUndoHide(ids: List<BookId>) {
    scope.launch {
      bookHider.show(ids)
    }
  }

  internal fun onSelectionStart(ids: List<BookId>) {
    selection = ids.toSet()
  }

  internal fun onSelectionToggle(ids: List<BookId>) {
    val selected = selectedIds()
    val toggled = if (selected.containsAll(ids)) selected - ids.toSet() else selected + ids
    selection = toggled.takeIf { it.isNotEmpty() }
  }

  internal fun onSelectAll() {
    // guard: the top bar still takes taps while it fades out
    if (selection != null) selection = shownBookIds
  }

  internal fun onSelectionClose() {
    selection = null
  }

  internal fun onSelectionHide() {
    val ids = selectedIds().toList()
    selection = null
    scope.launch {
      bookHider.hide(ids)
    }
  }

  internal fun onSelectionShow() {
    val ids = selectedIds().toList()
    selection = null
    scope.launch {
      bookHider.show(ids)
    }
  }

  internal fun onSelectionEdit(field: BookField) {
    scope.launch {
      val books = repo.all()
      // guard: while the books load, a second tap or an action that ends selecting can come in
      val ids = selectedIds()
      if (ids.isEmpty() || selectionEdit != null) return@launch
      val selectedBooks = books.filter { it.id in ids }
      selectionEdit =
        SelectionEditViewState(
          field = field,
          ids = selectedBooks.mapTo(mutableSetOf()) { it.id },
          // product: a value all of them share is likely what the listener wants to fix
          value = selectedBooks.map { field.of(it) }.distinct().singleOrNull().orEmpty(),
          suggestions = books.nameSuggestions { field.of(it) },
        )
    }
  }

  internal fun onSelectionEditSave(value: String) {
    val edit = selectionEdit?.takeUnless { it.saving || it.saved } ?: return
    selectionEdit = edit.copy(saving = true)
    scope.launch {
      val edited = selectedBooksEditor.set(edit.field, edit.ids, value)
      // product: the books that failed stay selected, so the listener can try again
      selection = edited.failed.takeIf { it.isNotEmpty() }
      selectionEdit = selectionEdit?.copy(saving = false, saved = true)
      Logger.d("Set the ${edit.field} of ${edited.count} books, ${edited.failed.size} failed")
      booksEdited.emit(edited)
    }
  }

  internal fun onSelectionEditDismiss() {
    selectionEdit = null
  }

  internal fun onUndoEdit(edited: BooksEdited) {
    scope.launch {
      val undone = selectedBooksEditor.undo(edited)
      if (undone.failed.isNotEmpty()) {
        Logger.d("Undo of the ${edited.field} failed for ${undone.failed.size} books")
        // product: like after a failed edit, so the listener sees which books kept the new value
        selection = selection.orEmpty() + undone.failed
        // guard: an undo of the undo would go in circles
        booksEdited.emit(undone.copy(count = 0, undo = emptyMap()))
      }
    }
  }

  private fun selectedIds(): Set<BookId> = selection.orEmpty() intersect shownBookIds

  internal fun onPlayClick(id: BookId) {
    playerController.playPause(id)
  }

  fun onShowFoldersClick() {
    navigator.goTo(Destination.FolderPicker)
  }

  fun onChooseFolderClick() {
    navigator.goTo(Destination.AddContent(Origin.Default))
  }

  fun onAudioSeriesClick() {
    if (rssFeeds.get()) navigator.goTo(Destination.FreeBooks(Origin.Default, withSources = true))
  }

  fun onFindFreeBooksClick() {
    freeBooks.open()
  }

  internal fun onUndoRemove(id: BookId) {
    scope.launch {
      freeBooks.restore(id)
    }
  }

  fun onSurveyClick() {
    scope.launch {
      val url = survey.url().first() ?: return@launch
      navigator.goTo(Destination.Website(survey.open(url)))
    }
  }

  fun onSurveyDismiss() {
    scope.launch {
      val url = survey.url().first() ?: return@launch
      survey.dismiss(url)
    }
  }

  fun onSupportCardClick() {
    scope.launch {
      supportCard.open()
    }
    navigator.goTo(Destination.SupportVoice)
  }

  fun onSupportCardDismiss() {
    scope.launch {
      supportCard.dismiss()
    }
  }

  fun onPermissionBugCardClick() {
    if (Build.VERSION.SDK_INT >= 30) {
      navigator.goTo(
        Destination.Activity(
          Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            .setData("package:com.android.externalstorage".toUri()),
        ),
      )
    }
  }
}

@Composable
private fun Book.itemViewState(
  currentBookId: BookId?,
  livePlaybackState: () -> LivePlaybackState?,
  unavailable: Boolean,
  download: DownloadBadge?,
): State<BookOverviewItemViewState> {
  if (id != currentBookId) {
    return rememberUpdatedState(toItemViewState(unavailable, download))
  }
  val currentPlaybackState by rememberUpdatedState(livePlaybackState)
  return remember(this, currentBookId, unavailable, download) {
    derivedStateOf {
      val livePlayback = currentPlaybackState()
      if (livePlayback != null) {
          overlay(livePlayback)
        } else {
          this
        }
        .toItemViewState(unavailable, download)
    }
  }
}

private fun DemoAudiobook.toItemViewState() =
  BookOverviewItemViewState(
    name = title,
    author = author,
    cover = coverUrl,
    progress = progress / 100F,
    id = id,
    time = BookTime.Remaining(remaining),
  )

private class SourcedLibrary(
  val books: List<Book>,
  val shownBooks: List<Book>,
  val sources: List<LibrarySourceViewState>,
)

/** guard: Distinguishes "no current book" from "not loaded yet". */
internal data class CurrentBook(val id: BookId?)
