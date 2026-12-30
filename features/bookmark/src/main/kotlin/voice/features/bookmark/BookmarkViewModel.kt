package voice.features.bookmark

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.Bookmark
import voice.core.data.isBookmarkTimeTaken
import voice.core.data.repo.BookRepository
import voice.core.data.repo.BookmarkRepo
import voice.core.data.repo.DeletedBookmark
import voice.core.kioskmode.KioskModeFeatureFlag
import voice.core.playback.CurrentBookResolver
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.PlayerController
import voice.core.playback.overlay
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.withDefaultSpeed
import voice.core.sleeptimer.SleepTimer
import voice.navigation.Navigator

@AssistedInject
class BookmarkViewModel(
  private val bookRepository: BookRepository,
  private val bookmarkRepo: BookmarkRepo,
  private val currentBookResolver: CurrentBookResolver,
  private val playStateManager: PlayStateManager,
  private val playerController: PlayerController,
  private val sleepTimer: SleepTimer,
  private val navigator: Navigator,
  private val clock: Clock,
  private val zone: () -> ZoneId,
  dispatcherProvider: DispatcherProvider,
  private val kioskModeFeatureFlag: KioskModeFeatureFlag,
  private val lastPlaybackSpeedStore: LastPlaybackSpeedStore,
  private val historyTabOpenStore: HistoryTabOpenStore,
  private val analytics: Analytics,
  @Assisted private val bookId: BookId,
  @Assisted private val editBookmarkId: String?,
) {

  private val scope = MainScope(dispatcherProvider)

  // guard: buffered, so that no undo gets lost while the screen still shows the snackbar of an
  // earlier one
  private val deletions = Channel<DeletedBookmark>(Channel.UNLIMITED)
  internal val deletedBookmarks: Flow<DeletedBookmark> = deletions.receiveAsFlow()

  private var sort by mutableStateOf(BookmarkSort.Recent)
  private var selectedCategory by mutableStateOf<Bookmark.Kind?>(null)
  private var draft by mutableStateOf<Draft?>(null)

  private var pickedTab by mutableStateOf<BookmarkTab?>(null)
  private var saving = false

  // platform: the view model outlives a rotation, so the same tab doesn't count again
  private var trackedTab: BookmarkTab? = null

  // guard: a jump or close leaves the screen, so a second tap must not go back once more
  private var leaving = false

  private var book: Book? = null
  private var bookmarks: List<Bookmark> = emptyList()

  @Composable
  internal fun viewState(): BookmarkViewState? {
    val kioskMode = remember { kioskModeFeatureFlag.get() }
    if (kioskMode) return kioskModeBookmarkViewState(tab = pickedTab ?: BookmarkTab.Bookmarks)

    // platform: saved, so that the editor does not open again once the screen comes back after
    // process death
    var openedEditorFromNavigation by rememberSaveable { mutableStateOf(false) }
    val defaultSpeed = remember { lastPlaybackSpeedStore.data }.collectAsState(initial = null).value
    val historyTabOpen =
      remember { historyTabOpenStore.data }.collectAsState(initial = null).value ?: return null
    val persistedBook =
      remember(bookId) { bookRepository.flow(bookId) }
        .collectAsState(initial = null)
        .value
        ?.withDefaultSpeed { defaultSpeed ?: return null } ?: return null
    // platform: the stored position lags behind while playing
    val livePlaybackState =
      remember(bookId) { playerController.livePlaybackStateFlow(bookId) }
        .collectAsStateWithLifecycle(initialValue = null)
        .value
    val book = livePlaybackState?.let(persistedBook::overlay) ?: persistedBook
    val bookmarks =
      remember(book.id, book.content.chapters) {
          bookmarkRepo.bookmarksFlow(book.content)
        }
        .collectAsState(initial = null)
        .value ?: return null
    this.book = book
    this.bookmarks = bookmarks

    LaunchedEffect(bookmarks) {
      val pending = draft ?: return@LaunchedEffect
      val latest = bookmarks.find { it.id == pending.bookmark.id } ?: return@LaunchedEffect
      draft = pending.withBookmark(latest)
    }

    LaunchedEffect(Unit) {
      if (!openedEditorFromNavigation && editBookmarkId != null) {
        openedEditorFromNavigation = true
        bookmarks.find { it.id.value.toString() == editBookmarkId }?.let { edit(it, isNew = false) }
      }
    }

    val playState by remember { playStateManager.playStateFlow }.collectAsState()
    val sleepTimerState by remember { sleepTimer.state }.collectAsState()
    val index = remember(book) { BookIndex(book) }
    val category = selectedCategory?.takeIf { selected -> bookmarks.any { it.kind == selected } }
    val visible = if (category == null) bookmarks else bookmarks.filter { it.kind == category }
    val now = clock.now()
    val tab =
      pickedTab
        ?: when {
          editBookmarkId != null -> BookmarkTab.Bookmarks
          historyTabOpen -> BookmarkTab.History
          else -> BookmarkTab.Bookmarks
        }
    LaunchedEffect(tab) {
      if (tab != trackedTab) {
        trackedTab = tab
        analytics.event(
          "bookmarks_tab",
          mapOf(
            "tab" to
              when (tab) {
                BookmarkTab.Bookmarks -> "bookmarks"
                BookmarkTab.History -> "history"
              },
          ),
        )
      }
    }
    return BookmarkViewState(
      bookTitle = book.name,
      bookAuthor = book.author,
      cover = book.coverUrl,
      playing =
        livePlaybackState?.showsPauseButton
          ?: (playState == PlayStateManager.PlayState.Playing(bookId)),
      sleepTimerActive = sleepTimerState.enabled,
      bookBar = bookBar(index, visible, book.content.playbackSpeed),
      sort = sort,
      categories = categoryCounts(bookmarks),
      selectedCategory = category,
      items = bookmarkListItems(index, visible, sort, now, zone()),
      totalCount = bookmarks.size,
      editor = draft?.let { editorViewState(index, it) },
      tab = tab,
    )
  }

  private fun editorViewState(
    index: BookIndex,
    draft: Draft,
  ): BookmarkEditorViewState? {
    val location = index.locate(draft.bookmark.chapterId, draft.time) ?: return null
    val chapterDuration = index.chapterDuration(draft.bookmark.chapterId) ?: 0L
    return BookmarkEditorViewState(
      id = draft.bookmark.id,
      isNew = draft.isNew,
      note = draft.note,
      kind = draft.kind,
      chapterNumber = location.chapterNumber,
      chapterName = location.chapterName,
      showChapter = index.chapterCount > 1,
      time = location.time,
      percent = location.percent,
      timeTaken = draft.isTimeTaken(),
      canMoveEarlier = draft.time in 1..chapterDuration,
      canMoveLater = draft.time < chapterDuration,
    )
  }

  internal fun onTabChange(tab: BookmarkTab) {
    pickedTab = tab
    scope.launch {
      historyTabOpenStore.updateData { tab == BookmarkTab.History }
    }
  }

  internal fun onSortChange(sort: BookmarkSort) {
    this.sort = sort
  }

  internal fun onCategoryClick(category: Bookmark.Kind?) {
    selectedCategory = if (selectedCategory == category) null else category
  }

  fun onBookmarkClick(id: Bookmark.Id) {
    if (leaving) return
    val bookmark = bookmarks.find { it.id == id } ?: return
    leaving = true
    analytics.event("bookmark_jump")
    playerController.jumpToBookmark(bookId, bookmark.time, bookmark.chapterId)
    navigator.goBack()
  }

  fun onBookmarkLongClick(id: Bookmark.Id) {
    val bookmark = bookmarks.find { it.id == id } ?: return
    edit(bookmark, isNew = false)
  }

  /** product: Saves the current position right away, the sheet only offers to add details. */
  fun onSaveClick() {
    // guard: a double tap would save the moment twice
    if (saving || draft != null) return
    saving = true
    scope.launch {
      try {
        val book = currentBookResolver.book(bookId) ?: return@launch
        val bookmark =
          bookmarkRepo.addBookmarkAtBookPosition(
            book = book,
            title = null,
          )
        analytics.event("bookmark_saved", mapOf("from" to "bookmarks_screen"))
        // ux: a filter for another kind would hide the new bookmark
        selectedCategory = null
        edit(bookmark, isNew = true)
      } finally {
        saving = false
      }
    }
  }

  internal fun onNoteChange(note: String) {
    draft = draft?.copy(note = note)
  }

  internal fun onKindChange(kind: Bookmark.Kind) {
    draft = draft?.copy(kind = kind)
  }

  internal fun onMoveEarlier() {
    moveBy(-NUDGE.inWholeMilliseconds)
  }

  internal fun onMoveLater() {
    moveBy(NUDGE.inWholeMilliseconds)
  }

  private fun moveBy(offset: Long) {
    val draft = draft ?: return
    val book = book ?: return
    val chapterDuration = BookIndex(book).chapterDuration(draft.bookmark.chapterId) ?: return
    if (draft.time > chapterDuration) return
    this.draft = draft.copy(time = (draft.time + offset).coerceIn(0L, chapterDuration))
  }

  private fun Draft.isTimeTaken(): Boolean =
    time != bookmark.time &&
      book?.chapters?.isBookmarkTimeTaken(bookmark.copy(time = time), bookmarks) == true

  /** product: Swiping the sheet away saves the other edits even when the time is taken. */
  internal fun onEditorDone() {
    val pending = draft ?: return
    draft = null
    val draft = if (pending.isTimeTaken()) pending.copy(time = pending.bookmark.time) else pending
    val updated = draft.updated()
    if (updated != draft.bookmark) {
      scope.launch {
        bookmarkRepo.updateBookmark(updated.id) { latest -> draft.withBookmark(latest).updated() }
      }
    }
    val noteWritten = updated.title != null && updated.title != draft.bookmark.title
    if (updated.kind != draft.bookmark.kind || noteWritten) {
      analytics.event(
        "bookmark_details",
        mapOf(
          "kind" to
            when (updated.kind) {
              Bookmark.Kind.Note -> "note"
              Bookmark.Kind.Favorite -> "favorite"
              Bookmark.Kind.Quote -> "quote"
              Bookmark.Kind.Revisit -> "revisit"
            },
          "note" to if (noteWritten) "yes" else "no",
        ),
      )
    }
  }

  internal fun onEditorUndo() {
    val draft = draft ?: return
    this.draft = null
    scope.launch {
      bookmarkRepo.deleteBookmark(draft.bookmark.id)
    }
  }

  internal fun onEditorDelete() {
    val draft = draft ?: return
    this.draft = null
    onDelete(draft.bookmark.id)
  }

  fun onDelete(id: Bookmark.Id) {
    if (bookmarks.none { it.id == id }) return
    scope.launch {
      val deleted = bookmarkRepo.deleteBookmark(id) ?: return@launch
      deletions.send(deleted)
    }
  }

  internal fun onUndoDelete(deleted: DeletedBookmark) {
    scope.launch {
      bookmarkRepo.restoreBookmark(deleted)
    }
  }

  fun onCloseClick() {
    if (leaving) return
    leaving = true
    navigator.goBack()
  }

  private fun edit(
    bookmark: Bookmark,
    isNew: Boolean,
  ) {
    draft =
      Draft(
        bookmark = bookmark,
        isNew = isNew,
        note = bookmark.title.orEmpty(),
        kind = bookmark.kind,
        time = bookmark.time,
      )
  }

  private data class Draft(
    val bookmark: Bookmark,
    val isNew: Boolean,
    val note: String,
    val kind: Bookmark.Kind,
    val time: Long,
  ) {
    fun withBookmark(latest: Bookmark): Draft =
      copy(
        bookmark = latest,
        note = if (note == bookmark.title.orEmpty()) latest.title.orEmpty() else note,
        kind = if (kind == bookmark.kind) latest.kind else kind,
        time =
          if (latest.chapterId == bookmark.chapterId && latest.time == bookmark.time) time
          else latest.time,
      )

    fun updated(): Bookmark =
      bookmark.copy(title = note.trim().takeIf { it.isNotEmpty() }, kind = kind, time = time)
  }

  @AssistedFactory
  interface Factory {
    fun create(
      bookId: BookId,
      editBookmarkId: String?,
    ): BookmarkViewModel
  }
}

internal val NUDGE = 15.seconds
