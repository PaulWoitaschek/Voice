package voice.features.bookmark

import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.withCompositionLocal
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.Bookmark
import voice.core.featureflag.MemoryFeatureFlag
import voice.core.kioskmode.KioskModeFeatureFlag
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlayerController
import voice.core.playback.playstate.PlayStateManager
import voice.core.sleeptimer.SleepTimerState
import voice.core.store.Store
import voice.core.ui.formatTime
import voice.navigation.Navigator

class BookmarkViewModelTest {

  @BeforeTest
  fun setMainDispatcher() {
    Dispatchers.setMain(UnconfinedTestDispatcher(scope.testScheduler))
  }

  @AfterTest
  fun resetMainDispatcher() {
    Dispatchers.resetMain()
  }

  private val scope = TestScope()
  private val arrival = testChapter()
  private val signal = testChapter()
  private val book =
    testBook(listOf(arrival, signal), currentChapter = signal.id, positionInChapter = 5.minutes)
  private val serverBook = testBook(listOf(arrival, signal), id = BookId("abs://item/echoes"))
  private val move = testBookmark(arrival, 60.seconds, title = "Move", bookId = serverBook.id)
  private val third =
    testBookmark(
      arrival,
      75.seconds,
      title = "Third",
      kind = Bookmark.Kind.Favorite,
      bookId = serverBook.id,
    )
  private val clock =
    object : Clock {
      override fun now(): Instant = today(10)
    }
  private val bookmarkRepo = FakeBookmarkRepo(clock)
  private val playState =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val livePlaybackState = MutableStateFlow<LivePlaybackState?>(null)
  private val playerController =
    mockk<PlayerController>(relaxed = true) {
      every { livePlaybackStateFlow(book.id) } returns livePlaybackState
      every { livePlaybackStateFlow(serverBook.id) } returns livePlaybackState
    }
  private val navigator =
    mockk<Navigator> {
      every { goBack() } just Runs
    }
  private val tabsSeen = mutableListOf<Map<String, String>>()
  private val analytics =
    mockk<Analytics>(relaxUnitFun = true) {
      every { event("bookmarks_tab", capture(tabsSeen)) } just Runs
    }

  private fun viewModel(
    editBookmarkId: String? = null,
    lastPlaybackSpeed: Float = 1F,
    historyTabOpenStore: Store<Boolean> = Store(true),
    book: Book = this.book,
  ) =
    BookmarkViewModel(
      bookRepository =
        mockk {
          every { flow(book.id) } returns flowOf(book)
        },
      bookmarkRepo = bookmarkRepo,
      currentBookResolver =
        mockk {
          coEvery { book(book.id) } returns book
        },
      playStateManager = PlayStateManager(playState),
      playerController = playerController,
      sleepTimer =
        mockk {
          every { state } returns MutableStateFlow(SleepTimerState.Disabled)
        },
      navigator = navigator,
      clock = clock,
      zone = { testZone },
      dispatcherProvider =
        DispatcherProvider(scope.coroutineContext, scope.coroutineContext, scope.coroutineContext),
      kioskModeFeatureFlag = KioskModeFeatureFlag(MemoryFeatureFlag(false)),
      lastPlaybackSpeedStore = LastPlaybackSpeedStore(Store(lastPlaybackSpeed)),
      historyTabOpenStore = HistoryTabOpenStore(historyTabOpenStore),
      analytics = analytics,
      bookId = book.id,
      editBookmarkId = editBookmarkId,
    )

  private fun BookmarkViewModel.test(
    validate: suspend ReceiveTurbine<BookmarkViewState?>.() -> Unit,
  ) = scope.runTest {
    backgroundScope
      .launchStartedMolecule {
        viewState()
      }
      .test {
        validate()
        cancelAndIgnoreRemainingEvents()
      }
  }

  @IgnorableReturnValue
  private suspend fun ReceiveTurbine<BookmarkViewState?>.awaitState(
    predicate: (BookmarkViewState) -> Boolean = { true },
  ): BookmarkViewState {
    while (true) {
      val state = awaitItem()
      if (state != null && predicate(state)) return state
    }
  }

  @Test
  fun `the screen opens on the history at first`() {
    viewModel().test {
      assertEquals(expected = BookmarkTab.History, actual = awaitState().tab)
    }
  }

  @Test
  fun `picking a tab keeps it for next time`() {
    val store = Store(true)
    val viewModel = viewModel(historyTabOpenStore = store)
    viewModel.test {
      awaitState()
      viewModel.onTabChange(BookmarkTab.Bookmarks)
      awaitState { it.tab == BookmarkTab.Bookmarks }
      scope.testScheduler.advanceUntilIdle()
      assertEquals(expected = false, actual = store.data.first())
    }
  }

  @Test
  fun `the screen opens on the bookmarks when they were open last`() {
    viewModel(historyTabOpenStore = Store(false)).test {
      assertEquals(expected = BookmarkTab.Bookmarks, actual = awaitState().tab)
    }
  }

  @Test
  fun `a bookmark to edit opens on the bookmarks`() {
    val bookmark = testBookmark(arrival, 1.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    viewModel(editBookmarkId = bookmark.id.value.toString()).test {
      assertEquals(expected = BookmarkTab.Bookmarks, actual = awaitState().tab)
    }
  }

  @Test
  fun `saving keeps the bookmark and opens its details`() {
    val viewModel = viewModel()
    viewModel.test {
      awaitState()
      viewModel.onSaveClick()
      val editor = awaitState { it.editor != null }.editor!!
      assertTrue(editor.isNew)
      assertEquals(expected = 2, actual = editor.chapterNumber)
      assertEquals(expected = chapterTime(5.minutes), actual = editor.time)
      assertEquals(
        expected = listOf(editor.id),
        actual = bookmarkRepo.bookmarks.value.map { it.id },
      )
    }
  }

  @Test
  fun `details are saved when done`() {
    val viewModel = viewModel()
    viewModel.test {
      awaitState()
      viewModel.onSaveClick()
      awaitState { it.editor != null }
      viewModel.onMoveEarlier()
      viewModel.onMoveEarlier()
      viewModel.onNoteChange("  Mira finds the signal ")
      viewModel.onKindChange(Bookmark.Kind.Quote)
      assertEquals(
        expected = chapterTime(4.5.minutes),
        actual = awaitState { it.editor?.kind == Bookmark.Kind.Quote }.editor?.time,
      )
      viewModel.onEditorDone()
      awaitState {
        it.editor == null &&
          it.items.any { item -> item is BookmarkListItem.Row && item.bookmark.note != null }
      }
      val saved = bookmarkRepo.bookmarks.value.single()
      assertEquals(expected = 4.5.minutes.inWholeMilliseconds, actual = saved.time)
      assertEquals(expected = "Mira finds the signal", actual = saved.title)
      assertEquals(expected = Bookmark.Kind.Quote, actual = saved.kind)
    }
  }

  @Test
  fun `dismissing an occupied Audiobookshelf second keeps the original time and saves the details`() {
    bookmarkRepo.bookmarks.value = listOf(move, third)
    val viewModel = viewModel(book = serverBook, editBookmarkId = move.id.value.toString())
    viewModel.test {
      awaitState { it.editor != null }
      viewModel.onMoveLater()
      viewModel.onNoteChange("Signal")
      viewModel.onKindChange(Bookmark.Kind.Quote)
      viewModel.onEditorDone()
      scope.testScheduler.advanceUntilIdle()
      assertEquals(
        expected = listOf(move.copy(title = "Signal", kind = Bookmark.Kind.Quote), third),
        actual = bookmarkRepo.bookmarks.value,
      )
    }
  }

  @Test
  fun `a nudge can pass an Audiobookshelf bookmark hidden by the filter`() {
    bookmarkRepo.bookmarks.value = listOf(move, third)
    val viewModel = viewModel(book = serverBook, editBookmarkId = move.id.value.toString())
    viewModel.test {
      awaitState { it.editor != null }
      viewModel.onCategoryClick(Bookmark.Kind.Note)
      awaitState { it.selectedCategory == Bookmark.Kind.Note }
      viewModel.onMoveLater()
      val occupied = awaitState { it.editor?.time == chapterTime(75.seconds) }.editor!!
      assertTrue(occupied.timeTaken)
      assertTrue(occupied.canMoveEarlier)
      assertTrue(occupied.canMoveLater)
      viewModel.onMoveLater()
      assertFalse(awaitState { it.editor?.time == chapterTime(90.seconds) }.editor!!.timeTaken)
      viewModel.onEditorDone()
      scope.testScheduler.advanceUntilIdle()
      assertEquals(listOf(move.copy(time = 90_000), third), bookmarkRepo.bookmarks.value)
    }
  }

  @Test
  fun `Audiobookshelf bookmarks that already share a second can still be edited`() {
    val duplicate = third.copy(time = move.time)
    bookmarkRepo.bookmarks.value = listOf(move, duplicate)
    val viewModel = viewModel(book = serverBook, editBookmarkId = move.id.value.toString())
    viewModel.test {
      assertFalse(awaitState { it.editor != null }.editor!!.timeTaken)
      viewModel.onNoteChange("Signal")
      viewModel.onEditorDone()
      scope.testScheduler.advanceUntilIdle()
      assertEquals(listOf(move.copy(title = "Signal"), duplicate), bookmarkRepo.bookmarks.value)
    }
  }

  @Test
  fun `a local bookmark can move onto another bookmark`() {
    val bookmark = testBookmark(arrival, 60.seconds)
    val other = testBookmark(arrival, 75.seconds)
    bookmarkRepo.bookmarks.value = listOf(bookmark, other)
    val viewModel = viewModel(editBookmarkId = bookmark.id.value.toString())
    viewModel.test {
      awaitState { it.editor != null }
      viewModel.onMoveLater()
      assertFalse(awaitState { it.editor?.time == chapterTime(75.seconds) }.editor!!.timeTaken)
      viewModel.onEditorDone()
      scope.testScheduler.advanceUntilIdle()
      assertEquals(listOf(bookmark.copy(time = other.time), other), bookmarkRepo.bookmarks.value)
    }
  }

  @Test
  fun `a chapter change cancels a nudge but keeps the local note and the new kind`() {
    val bookmark = testBookmark(signal, 2.minutes, title = "Static")
    val moved = bookmark.copy(chapterId = arrival.id, kind = Bookmark.Kind.Favorite)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel(editBookmarkId = bookmark.id.value.toString())
    viewModel.test {
      awaitState { it.editor != null }
      viewModel.onNoteChange("Signal")
      viewModel.onMoveEarlier()
      viewModel.onEditorDone()
      bookmarkRepo.bookmarks.value = listOf(moved)
      scope.testScheduler.advanceUntilIdle()
      assertEquals(
        expected = listOf(moved.copy(title = "Signal")),
        actual = bookmarkRepo.bookmarks.value,
      )
    }
  }

  @Test
  fun `a time change cancels a nudge but keeps the local kind and the new note`() {
    val bookmark = testBookmark(signal, 2.minutes, title = "Static")
    val moved = bookmark.copy(title = "Signal", time = 3.minutes.inWholeMilliseconds)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel(editBookmarkId = bookmark.id.value.toString())
    viewModel.test {
      awaitState { it.editor != null }
      viewModel.onKindChange(Bookmark.Kind.Quote)
      viewModel.onMoveEarlier()
      viewModel.onEditorDone()
      bookmarkRepo.bookmarks.value = listOf(moved)
      scope.testScheduler.advanceUntilIdle()
      assertEquals(
        expected = listOf(moved.copy(kind = Bookmark.Kind.Quote)),
        actual = bookmarkRepo.bookmarks.value,
      )
    }
  }

  @Test
  fun `an open editor follows the bookmark to its new chapter and keeps the note`() {
    val bookmark = testBookmark(signal, 2.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel(editBookmarkId = bookmark.id.value.toString())
    viewModel.test {
      awaitState { it.editor != null }
      viewModel.onNoteChange("Signal")
      bookmarkRepo.bookmarks.value =
        listOf(bookmark.copy(chapterId = arrival.id, time = 3.minutes.inWholeMilliseconds))
      val editor = awaitState { it.editor?.chapterNumber == 1 }.editor!!
      assertEquals(expected = chapterTime(3.minutes), actual = editor.time)
      assertEquals(expected = "Signal", actual = editor.note)
    }
  }

  @Test
  fun `finishing a note does not restore a bookmark deleted during the edit`() {
    val bookmark = testBookmark(signal, 2.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel(editBookmarkId = bookmark.id.value.toString())
    viewModel.test {
      awaitState { it.editor != null }
      viewModel.onNoteChange("Signal")
      bookmarkRepo.deleteBookmark(bookmark.id)
      viewModel.onEditorDone()
      scope.testScheduler.advanceUntilIdle()
      assertEquals(expected = emptyList(), actual = bookmarkRepo.bookmarks.value)
    }
  }

  @Test
  fun `undo removes the bookmark just saved`() {
    val viewModel = viewModel()
    viewModel.test {
      awaitState()
      viewModel.onSaveClick()
      awaitState { it.editor != null }
      viewModel.onEditorUndo()
      awaitState { it.editor == null && it.totalCount == 0 }
      assertEquals(expected = emptyList(), actual = bookmarkRepo.bookmarks.value)
    }
  }

  @Test
  fun `a deleted bookmark can be brought back`() {
    val bookmark = testBookmark(signal, 2.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onDelete(bookmark.id)
      val deleted = viewModel.deletedBookmarks.first()
      assertEquals(bookmark, deleted.bookmark)
      awaitState { it.totalCount == 0 }
      viewModel.onUndoDelete(deleted)
      awaitState { it.totalCount == 1 }
      assertEquals(expected = listOf(bookmark), actual = bookmarkRepo.bookmarks.value)
    }
  }

  @Test
  fun `undo from the editor restores the position at deletion`() {
    val note = testBookmark(signal, 45.seconds, title = "Signal")
    val moved = note.copy(chapterId = arrival.id, time = 15_000)
    bookmarkRepo.bookmarks.value = listOf(note)
    val viewModel = viewModel(editBookmarkId = note.id.value.toString())
    viewModel.test {
      awaitState { it.editor != null }
      bookmarkRepo.bookmarks.value = listOf(moved)
      viewModel.onEditorDelete()
      val deleted = viewModel.deletedBookmarks.first()
      awaitState { it.totalCount == 0 }

      viewModel.onUndoDelete(deleted)
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkClick(note.id)
      verify { playerController.jumpToBookmark(book.id, moved.time, moved.chapterId) }
    }
  }

  @Test
  fun `deleting quickly in a row keeps the undo for each`() {
    val bookmarks = List(3) { testBookmark(signal, (it + 1).minutes) }
    bookmarkRepo.bookmarks.value = bookmarks
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 3 }
      val shown = mutableListOf<Bookmark>()
      scope.backgroundScope.launch {
        viewModel.deletedBookmarks.collect { deleted ->
          shown += deleted.bookmark
          delay(4.seconds)
        }
      }
      bookmarks.forEach { viewModel.onDelete(it.id) }
      awaitState { it.totalCount == 0 }
      // platform: advanceUntilIdle doesn't run the background collector
      scope.testScheduler.advanceTimeBy(1.minutes)
      assertEquals(expected = bookmarks, actual = shown)
    }
  }

  @Test
  fun `saving shows all kinds again, so the new bookmark is not filtered away`() {
    bookmarkRepo.bookmarks.value =
      listOf(testBookmark(arrival, 1.minutes, kind = Bookmark.Kind.Favorite))
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onCategoryClick(Bookmark.Kind.Favorite)
      awaitState { it.selectedCategory == Bookmark.Kind.Favorite }
      viewModel.onSaveClick()
      val state = awaitState { it.editor != null && it.totalCount == 2 }
      assertNull(state.selectedCategory)
      assertTrue(
        state.items.any { it is BookmarkListItem.Row && it.bookmark.id == state.editor?.id },
      )
    }
  }

  @Test
  fun `a double tap saves the moment once`() {
    val viewModel = viewModel()
    viewModel.test {
      awaitState()
      viewModel.onSaveClick()
      viewModel.onSaveClick()
      awaitState { it.editor != null }
      scope.testScheduler.advanceUntilIdle()
      assertEquals(expected = 1, actual = bookmarkRepo.bookmarks.value.size)
    }
  }

  @Test
  fun `a double tap on a bookmark jumps and goes back once`() {
    val bookmark = testBookmark(arrival, 2.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkClick(bookmark.id)
      scope.testScheduler.advanceUntilIdle()
      viewModel.onBookmarkClick(bookmark.id)
      viewModel.onCloseClick()
      scope.testScheduler.advanceUntilIdle()
      verify(exactly = 1) {
        playerController.jumpToBookmark(any(), any(), any())
        navigator.goBack()
      }
    }
  }

  @Test
  fun `the time left of a book that was never played is at the last speed`() {
    viewModel(lastPlaybackSpeed = 2F).test {
      val state = awaitState { it.bookBar != null }
      assertEquals(
        expected = formatTime(2.5.minutes.inWholeMilliseconds),
        actual = state.bookBar!!.remaining,
      )
    }
  }

  @Test
  fun `the position is the player's`() {
    val viewModel = viewModel()
    viewModel.onSortChange(BookmarkSort.Story)
    viewModel.test {
      awaitState { it.bookBar?.percent == 75 }
      livePlaybackState.value =
        LivePlaybackState(
          bookId = book.id,
          chapterId = arrival.id,
          positionMs = 2.minutes.inWholeMilliseconds,
          isPlaying = false,
          wantsPlayback = true,
          showsPauseButton = true,
          playbackSpeed = 1F,
        )
      val state = awaitState { it.bookBar?.percent == 10 }
      assertTrue(state.playing)
      val youAreHere = state.items.filterIsInstance<BookmarkListItem.YouAreHere>().single()
      assertEquals(expected = chapterTime(2.minutes), actual = youAreHere.time)
    }
  }

  @Test
  fun `bookmarks start with the newest`() {
    val older = testBookmark(arrival, 2.minutes, addedAt = today(8))
    val newer = testBookmark(arrival, 1.minutes, addedAt = today(9))
    bookmarkRepo.bookmarks.value = listOf(older, newer)
    viewModel().test {
      val rows = awaitState { it.items.size == 2 }.items.filterIsInstance<BookmarkListItem.Row>()
      assertEquals(expected = listOf(newer.id, older.id), actual = rows.map { it.bookmark.id })
    }
  }

  @Test
  fun `clicking a bookmark names the book and closes the screen`() {
    val bookmark = testBookmark(arrival, 2.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    playState.value = PlayStateManager.PlayState.Playing(book.id)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkClick(bookmark.id)
      scope.testScheduler.advanceUntilIdle()
      verify {
        playerController.jumpToBookmark(book.id, 2.minutes.inWholeMilliseconds, arrival.id)
        navigator.goBack()
      }
    }
  }

  @Test
  fun `clicking a bookmark while another book plays still names the visible book`() {
    val bookmark = testBookmark(arrival, 2.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    playState.value = PlayStateManager.PlayState.Playing(BookId("other"))
    val viewModel = viewModel()
    viewModel.test {
      assertFalse(awaitState { it.totalCount == 1 }.playing)
      viewModel.onBookmarkClick(bookmark.id)
      scope.testScheduler.advanceUntilIdle()
      verify {
        playerController.jumpToBookmark(book.id, 2.minutes.inWholeMilliseconds, arrival.id)
      }
      verify(exactly = 0) { playerController.playBook(any()) }
    }
  }

  @Test
  fun `opening for a bookmark shows its details`() {
    val bookmark = testBookmark(signal, 2.minutes, title = "Static")
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel(editBookmarkId = bookmark.id.value.toString())
    viewModel.test {
      val editor = awaitState { it.editor != null }.editor!!
      assertEquals(expected = false, actual = editor.isNew)
      assertEquals(expected = "Static", actual = editor.note)
    }
  }

  @Test
  fun `the details opened for a bookmark stay closed once the screen comes back`() = scope.runTest {
    val bookmark = testBookmark(signal, 2.minutes, title = "Static")
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val editBookmarkId = bookmark.id.value.toString()
    val registry = SaveableStateRegistry(restoredValues = null, canBeSaved = { true })
    viewModel(editBookmarkId = editBookmarkId).states(registry).test {
      awaitState { it.editor != null }
      cancelAndIgnoreRemainingEvents()
    }

    val restored =
      SaveableStateRegistry(restoredValues = registry.performSave(), canBeSaved = { true })
    viewModel(editBookmarkId = editBookmarkId).states(restored).test {
      assertNull(awaitState().editor)
      testScheduler.runCurrent()
      expectNoEvents()
    }
  }

  private fun BookmarkViewModel.states(registry: SaveableStateRegistry) =
    scope.backgroundScope.launchStartedMolecule {
      withCompositionLocal(LocalSaveableStateRegistry provides registry) {
        viewState()
      }
    }

  @Test
  fun `editing a note beyond a shorter file keeps its original time`() {
    val bookmark = testBookmark(signal, 11.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkLongClick(bookmark.id)
      val editor = awaitState { it.editor != null }.editor!!
      assertFalse(editor.canMoveEarlier)
      assertFalse(editor.canMoveLater)
      viewModel.onMoveEarlier()
      viewModel.onNoteChange("Signal")
      viewModel.onEditorDone()
      scope.testScheduler.advanceUntilIdle()
      assertEquals(bookmark.copy(title = "Signal"), bookmarkRepo.bookmarks.value.single())
    }
  }

  @Test
  fun `nudging stops at the start of the chapter`() {
    val bookmark = testBookmark(signal, 10.seconds)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkLongClick(bookmark.id)
      awaitState { it.editor?.canMoveEarlier == true }
      viewModel.onMoveEarlier()
      val editor = awaitState { it.editor?.canMoveEarlier == false }.editor!!
      assertEquals(expected = chapterTime(0.seconds), actual = editor.time)
      assertNull(editor.chapterName)
    }
  }

  private fun tabsSeen(): List<String?> {
    scope.testScheduler.runCurrent()
    return tabsSeen.map { it["tab"] }
  }

  @Test
  fun `player, the screen was last left on history, open bookmarks and history, history seen`() {
    viewModel(historyTabOpenStore = Store(true)).test {
      awaitState()
      assertEquals(expected = listOf("history"), actual = tabsSeen())
    }
  }

  @Test
  fun `player, the screen was last left on bookmarks, open bookmarks and history, bookmarks seen`() {
    viewModel(historyTabOpenStore = Store(false)).test {
      awaitState()
      assertEquals(expected = listOf("bookmarks"), actual = tabsSeen())
    }
  }

  @Test
  fun `bookmarks tab, switch to the history tab, history seen`() {
    val viewModel = viewModel(historyTabOpenStore = Store(false))
    viewModel.test {
      awaitState()
      viewModel.onTabChange(BookmarkTab.History)
      awaitState { it.tab == BookmarkTab.History }
      assertEquals(expected = listOf("bookmarks", "history"), actual = tabsSeen())
    }
  }

  @Test
  fun `history tab, switch to the bookmarks tab, bookmarks seen`() {
    val viewModel = viewModel(historyTabOpenStore = Store(true))
    viewModel.test {
      awaitState()
      viewModel.onTabChange(BookmarkTab.Bookmarks)
      awaitState { it.tab == BookmarkTab.Bookmarks }
      assertEquals(expected = listOf("history", "bookmarks"), actual = tabsSeen())
    }
  }

  @Test
  fun `the tab seen counts once when the same tab is tapped again`() {
    val viewModel = viewModel(historyTabOpenStore = Store(true))
    viewModel.test {
      awaitState()
      viewModel.onTabChange(BookmarkTab.History)
      assertEquals(expected = listOf("history"), actual = tabsSeen())
    }
  }

  @Test
  fun `the screen comes back after a rotation, the tab seen counts once`() = scope.runTest {
    val viewModel = viewModel(historyTabOpenStore = Store(true))
    val firstComposition = Job(backgroundScope.coroutineContext[Job])
    CoroutineScope(backgroundScope.coroutineContext + firstComposition)
      .launchStartedMolecule { viewModel.viewState() }
      .test {
        awaitState()
        cancelAndIgnoreRemainingEvents()
      }
    testScheduler.runCurrent()

    firstComposition.cancel()
    backgroundScope
      .launchStartedMolecule { viewModel.viewState() }
      .test {
        awaitState()
        cancelAndIgnoreRemainingEvents()
      }

    assertEquals(expected = listOf("history"), actual = tabsSeen())
  }

  @Test
  fun `bookmark editor, change only the kind of a bookmark with an old note, details added without a note`() {
    val bookmark = testBookmark(signal, 2.minutes, title = "Static")
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkLongClick(bookmark.id)
      awaitState { it.editor != null }
      viewModel.onKindChange(Bookmark.Kind.Favorite)
      awaitState { it.editor?.kind == Bookmark.Kind.Favorite }
      viewModel.onEditorDone()
      verify(exactly = 1) {
        analytics.event("bookmark_details", mapOf("kind" to "favorite", "note" to "no"))
      }
    }
  }

  @Test
  fun `bookmarks screen, tap save, bookmark saved from the bookmarks screen`() {
    val viewModel = viewModel()
    viewModel.test {
      awaitState()
      viewModel.onSaveClick()
      awaitState { it.editor != null }
      verify(exactly = 1) {
        analytics.event("bookmark_saved", mapOf("from" to "bookmarks_screen"))
      }
    }
  }

  @Test
  fun `bookmark editor, pick a kind, write a note, tap done, details added with the kind and that a note was written`() {
    val viewModel = viewModel()
    viewModel.test {
      awaitState()
      viewModel.onSaveClick()
      awaitState { it.editor != null }
      viewModel.onKindChange(Bookmark.Kind.Quote)
      viewModel.onNoteChange("Mira finds the signal")
      awaitState { it.editor?.kind == Bookmark.Kind.Quote }
      viewModel.onEditorDone()
      verify(exactly = 1) {
        analytics.event("bookmark_details", mapOf("kind" to "quote", "note" to "yes"))
      }
    }
  }

  @Test
  fun `bookmark details report each kind`() {
    val viewModel = viewModel()
    viewModel.test {
      awaitState()
      listOf(Bookmark.Kind.Note, Bookmark.Kind.Favorite, Bookmark.Kind.Quote, Bookmark.Kind.Revisit)
        .forEach { kind ->
          viewModel.onSaveClick()
          awaitState { it.editor != null }
          viewModel.onKindChange(kind)
          viewModel.onNoteChange("A note")
          awaitState { it.editor.let { editor -> editor?.kind == kind && editor.note == "A note" } }
          viewModel.onEditorDone()
          awaitState { it.editor == null }
        }
      val details = mutableListOf<Map<String, String>>()
      verify { analytics.event("bookmark_details", capture(details)) }
      assertEquals(
        expected = listOf("note", "favorite", "quote", "revisit"),
        actual = details.map { it["kind"] },
      )
    }
  }

  @Test
  fun `bookmark editor, tap done without a change, nothing`() {
    val viewModel = viewModel()
    viewModel.test {
      awaitState()
      viewModel.onSaveClick()
      awaitState { it.editor != null }
      viewModel.onEditorDone()
      scope.testScheduler.advanceUntilIdle()
      verify(exactly = 0) { analytics.event("bookmark_details", any()) }
    }
  }

  @Test
  fun `bookmark editor, clear the note, tap done, nothing`() {
    val bookmark = testBookmark(signal, 2.minutes, title = "Static")
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkLongClick(bookmark.id)
      awaitState { it.editor != null }
      viewModel.onNoteChange("")
      awaitState { it.editor?.note == "" }
      viewModel.onEditorDone()
      scope.testScheduler.advanceUntilIdle()
      assertNull(bookmarkRepo.bookmarks.value.single().title)
      verify(exactly = 0) { analytics.event("bookmark_details", any()) }
    }
  }

  @Test
  fun `audiobookshelf, a bookmark from another device arrives, nothing`() {
    viewModel().test {
      awaitState()
      bookmarkRepo.bookmarks.value = listOf(testBookmark(signal, 2.minutes, title = "Static"))
      awaitState { it.totalCount == 1 }
      scope.testScheduler.runCurrent()
      verify(exactly = 0) { analytics.event(neq("bookmarks_tab"), any()) }
    }
  }

  @Test
  fun `bookmarks screen, playing, tap a bookmark, jumped to a bookmark`() {
    val bookmark = testBookmark(arrival, 2.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    playState.value = PlayStateManager.PlayState.Playing(book.id)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkClick(bookmark.id)
      scope.testScheduler.advanceUntilIdle()
      verify(exactly = 1) { analytics.event("bookmark_jump") }
      verify { playerController.jumpToBookmark(book.id, bookmark.time, bookmark.chapterId) }
    }
  }

  @Test
  fun `bookmarks screen, paused, tap a bookmark, jumped to a bookmark, still paused`() {
    val bookmark = testBookmark(arrival, 2.minutes)
    bookmarkRepo.bookmarks.value = listOf(bookmark)
    val viewModel = viewModel()
    viewModel.test {
      awaitState { it.totalCount == 1 }
      viewModel.onBookmarkClick(bookmark.id)
      scope.testScheduler.advanceUntilIdle()
      verify(exactly = 1) { analytics.event("bookmark_jump") }
      verify(exactly = 0) { playerController.playBook(any()) }
    }
  }
}
