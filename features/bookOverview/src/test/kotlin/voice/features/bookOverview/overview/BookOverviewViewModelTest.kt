package voice.features.bookOverview.overview

import android.net.Uri
import androidx.lifecycle.Lifecycle
import app.cash.turbine.test
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import java.time.DayOfWeek
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.AudiobookshelfConnection
import voice.core.audiobookshelf.PickedLibrary
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerBookEdit
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.ServerEdit
import voice.core.audiobookshelf.ServerLibrary
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.CustomMetadata
import voice.core.data.audioSeriesId
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderType
import voice.core.data.repo.BookRepository
import voice.core.data.repo.FinishedBook
import voice.core.data.repo.ListeningStatsRepo
import voice.core.data.repo.ListeningSummary
import voice.core.data.store.CurrentBookStore
import voice.core.data.supporter.SupporterStatus
import voice.core.data.supporter.SupporterStatusStore
import voice.core.featureflag.MemoryFeatureFlag
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.RssAdditions
import voice.core.freebooks.RssFeedsFeatureFlag
import voice.core.kioskmode.KioskModeDemoData
import voice.core.kioskmode.KioskModeFeatureFlag
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlayerController
import voice.core.playback.overlay
import voice.core.playback.playstate.PlayStateManager
import voice.core.scanner.DeviceHasStoragePermissionBug
import voice.core.scanner.MediaScanTrigger
import voice.core.store.Store
import voice.core.ui.GridCount
import voice.core.ui.GridMode
import voice.core.ui.GridModeStore
import voice.features.bookOverview.TestLifecycleOwner
import voice.features.bookOverview.book
import voice.features.bookOverview.chapter
import voice.features.bookOverview.freeBooks.LibraryFreeBooks
import voice.features.bookOverview.hideBook.BookHider
import voice.features.bookOverview.hideBook.HiddenBooks
import voice.features.bookOverview.launchStartedMolecule
import voice.features.bookOverview.select.BookField
import voice.features.bookOverview.select.BookSelectionRequests
import voice.features.bookOverview.select.BooksEdited
import voice.features.bookOverview.select.SelectedBooksEditor
import voice.features.bookOverview.stats.WeekListening
import voice.features.bookOverview.support.SupportCard
import voice.features.bookOverview.support.SupportCardAnsweredStore
import voice.features.bookOverview.survey.HandledSurveysStore
import voice.features.bookOverview.survey.Survey
import voice.features.bookOverview.survey.SurveyUrlFeatureFlag
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

class BookOverviewViewModelTest {

  private val testDispatcher = UnconfinedTestDispatcher()

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @AfterTest
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private val connected =
    AudiobookshelfConnection("server", "listener", listOf("library"), needsLogin = false)
  private val connection = MutableStateFlow<AudiobookshelfConnection?>(null)
  private val serverAccount =
    mockk<ServerAccount> {
      every { this@mockk.connection } returns this@BookOverviewViewModelTest.connection
    }
  private val serverLibrary =
    mockk<ServerLibrary>(relaxUnitFun = true) {
      every { syncing } returns MutableStateFlow(false)
      every { unavailableBooks } returns flowOf(emptySet())
      every { libraries } returns flowOf(emptyList())
    }
  private val serverDownloads =
    mockk<ServerDownloads> {
      every { states } returns flowOf(emptyMap())
    }
  // platform: combine yields, and the test dispatcher's scheduler isn't the one runTest advances
  private val dispatcherProvider =
    DispatcherProvider(
      main = testDispatcher,
      io = Dispatchers.Unconfined,
      mainImmediate = testDispatcher,
    )
  private val audiobookFolders =
    mockk<AudiobookFolders> {
      every { all() } returns flowOf(emptyMap())
      every { withoutAccess() } returns flowOf(emptyMap())
    }
  private val emptyLibraryTracker = mockk<EmptyLibraryTracker>(relaxUnitFun = true)
  private val rssAdditions = RssAdditions()

  @Test
  fun `state updates the current book item from live playback`() = runTest {
    val currentBook = book(name = "Current", time = 1_000)
    val otherBook = book(name = "Other", time = 2_000)
    val livePlaybackFlow = MutableStateFlow<LivePlaybackState?>(null)
    val viewModel =
      BookOverviewViewModel(
        repo =
          mockk<BookRepository> {
            every { flow() } returns MutableStateFlow(listOf(currentBook, otherBook))
          },
        mediaScanner =
          mockk<MediaScanTrigger> {
            every { scannerActive } returns MutableStateFlow(false)
            every { scan(any()) } just Runs
          },
        playStateManager = PlayStateManager(),
        playerController =
          mockk<PlayerController> {
            every { livePlaybackStateFlow(currentBook.id) } returns livePlaybackFlow
          },
        currentBookStoreDataStore = CurrentBookStore(Store(currentBook.id)) { true },
        gridModeStore = GridModeStore(Store(GridMode.LIST)),
        gridCount =
          mockk<GridCount> {
            every { useGridAsDefault() } returns false
          },
        navigator = mockk<Navigator>(),
        deviceHasStoragePermissionBug =
          mockk<DeviceHasStoragePermissionBug> {
            every { hasBug } returns MutableStateFlow(false)
          },
        kioskModeFeatureFlag = KioskModeFeatureFlag(MemoryFeatureFlag(false)),
        rssFeeds = RssFeedsFeatureFlag(MemoryFeatureFlag(false)),
        dispatcherProvider = dispatcherProvider,
        serverAccount = serverAccount,
        serverLibrary = serverLibrary,
        serverDownloads = serverDownloads,
        audiobookFolders = audiobookFolders,
        emptyLibraryTracker = emptyLibraryTracker,
        survey = survey(),
        showHiddenBooksStore = ShowHiddenBooksStore(Store(false)),
        libraryGroupingStore = LibraryGroupingStore(Store(LibraryGrouping.Series)),
        showNotDownloadedBooksStore = ShowNotDownloadedBooksStore(Store(true)),
        hiddenSourcesStore = HiddenSourcesStore(Store(emptySet())),
        bookHider = BookHider(mockk()),
        bookSelectionRequests = BookSelectionRequests(),
        selectedBooksEditor = SelectedBooksEditor(mockk(), serverLibrary),
        weekListening = weekListening(),
        supportCard = supportCard(eligible = false),
        freeBooks = freeBooks(),
        freeBookLibrary = freeBookLibrary(),
        rssAdditions = rssAdditions,
        freeBooksExperiment = mockk { every { inTestGroup } returns flowOf(false) },
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val initial = awaitItem()
        val initialOtherItem = initial.book(otherBook.id)

        assertEquals(expected = currentBook.toItemViewState(), actual = initial.hero?.value)
        assertEquals(expected = otherBook.toItemViewState(), actual = initialOtherItem)
        assertEquals(
          expected = listOf(otherBook.id.value),
          actual = initial.keys(BookCategory.CURRENT),
        )
        assertEquals(expected = currentBook.id, actual = initial.currentBookId)

        val livePlaybackState =
          LivePlaybackState(
            bookId = currentBook.id,
            chapterId = currentBook.chapters.first().id,
            positionMs = 6_000,
            isPlaying = true,
            playbackSpeed = 1F,
          )
        livePlaybackFlow.value = livePlaybackState
        yield()

        assertEquals(
          expected = currentBook.overlay(livePlaybackState).toItemViewState(),
          actual = initial.hero?.value,
        )
        assertEquals(expected = initialOtherItem, actual = initial.book(otherBook.id))
        expectNoEvents()
      }
  }

  @Test
  fun `the books and the live position are only collected while the library is started`() =
    runTest {
      val currentBook = book(name = "Current")
      val books = MutableStateFlow(listOf(currentBook))
      val livePlaybackFlow = MutableStateFlow<LivePlaybackState?>(null)
      val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
      val viewModel =
        viewModel(
          currentBookId = currentBook.id,
          repo = mockk { every { flow() } returns books },
          playerController =
            mockk {
              every { livePlaybackStateFlow(currentBook.id) } returns livePlaybackFlow
            },
        )

      backgroundScope
        .launchStartedMolecule(lifecycleOwner) { viewModel.state() }
        .first { it != BookOverviewViewState.Loading }
      runCurrent()
      assertEquals(expected = 1, actual = books.subscriptionCount.value)
      assertEquals(expected = 1, actual = livePlaybackFlow.subscriptionCount.value)

      lifecycleOwner.lifecycle.currentState = Lifecycle.State.CREATED
      runCurrent()
      assertEquals(expected = 0, actual = books.subscriptionCount.value)
      assertEquals(expected = 0, actual = livePlaybackFlow.subscriptionCount.value)

      lifecycleOwner.lifecycle.currentState = Lifecycle.State.STARTED
      runCurrent()
      assertEquals(expected = 1, actual = books.subscriptionCount.value)
      assertEquals(expected = 1, actual = livePlaybackFlow.subscriptionCount.value)
    }

  @Test
  fun `state uses demo books in kiosk mode`() = runTest {
    val viewModel =
      BookOverviewViewModel(
        repo =
          mockk<BookRepository> {
            every { flow() } returns MutableStateFlow(emptyList())
          },
        mediaScanner =
          mockk<MediaScanTrigger> {
            every { scannerActive } returns MutableStateFlow(false)
            every { scan(any()) } just Runs
          },
        playStateManager = PlayStateManager(),
        playerController = mockk(),
        currentBookStoreDataStore = CurrentBookStore(Store(null)) { true },
        gridModeStore = GridModeStore(Store(GridMode.LIST)),
        gridCount =
          mockk<GridCount> {
            every { useGridAsDefault() } returns false
          },
        navigator = mockk<Navigator>(),
        deviceHasStoragePermissionBug =
          mockk<DeviceHasStoragePermissionBug> {
            every { hasBug } returns MutableStateFlow(false)
          },
        kioskModeFeatureFlag = KioskModeFeatureFlag(MemoryFeatureFlag(true)),
        rssFeeds = RssFeedsFeatureFlag(MemoryFeatureFlag(false)),
        dispatcherProvider = dispatcherProvider,
        serverAccount = serverAccount,
        serverLibrary = serverLibrary,
        serverDownloads = serverDownloads,
        audiobookFolders = audiobookFolders,
        emptyLibraryTracker = emptyLibraryTracker,
        survey = survey(),
        showHiddenBooksStore = ShowHiddenBooksStore(Store(false)),
        libraryGroupingStore = LibraryGroupingStore(Store(LibraryGrouping.Series)),
        showNotDownloadedBooksStore = ShowNotDownloadedBooksStore(Store(true)),
        hiddenSourcesStore = HiddenSourcesStore(Store(emptySet())),
        bookHider = BookHider(mockk()),
        bookSelectionRequests = BookSelectionRequests(),
        selectedBooksEditor = SelectedBooksEditor(mockk(), serverLibrary),
        weekListening = weekListening(),
        supportCard = supportCard(eligible = false),
        freeBooks = freeBooks(),
        freeBookLibrary = freeBookLibrary(),
        rssAdditions = rssAdditions,
        freeBooksExperiment = mockk { every { inTestGroup } returns flowOf(false) },
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        val state = awaitItem()
        assertEquals(
          expected =
            KioskModeDemoData.demoAudiobooks.map { it.id.value } -
              KioskModeDemoData.currentlyPlaying.id.value,
          actual = state.keys(BookCategory.CURRENT),
        )
        assertEquals(expected = "Echoes of Tomorrow", actual = state.hero?.value?.name)
        assertEquals(expected = KioskModeDemoData.currentlyPlaying.id, actual = state.currentBookId)
        assertEquals(expected = false, actual = state.showFolderAccessBadge)
        assertEquals(expected = false, actual = state.showFilterIcon)
      }
  }

  @Test
  fun `the books of a series are one stack, which keeps the book that is continued`() = runTest {
    val first =
      book(
        name = "First",
        series = "Saga",
        part = "1",
        status = BookCategory.FINISHED,
        lastPlayedAt = Instant.fromEpochSeconds(1),
      )
    val second =
      book(
        name = "Second",
        series = "Saga",
        part = "2",
        time = 1_000,
        lastPlayedAt = Instant.fromEpochSeconds(3),
      )
    val single = book(name = "Single", time = 1_000, lastPlayedAt = Instant.fromEpochSeconds(2))
    val viewModel = viewModel(books = listOf(first, second, single), currentBookId = second.id)

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(expected = "Second", actual = state.hero?.value?.name)
        assertEquals(expected = "Saga 2", actual = state.hero?.value?.series)
        assertEquals(
          expected = listOf("series:saga", single.id.value),
          actual = state.keys(BookCategory.CURRENT),
        )
        val stack = state.sections.getValue(BookCategory.CURRENT).first() as LibraryItem.Series
        assertEquals(expected = 2, actual = stack.series.bookCount)
        assertEquals(expected = 1, actual = stack.series.finishedCount)
        assertEquals(expected = 2, actual = state.inProgressCount)
      }
  }

  @Test
  fun `the library has the time listened this week`() = runTest {
    val viewModel = viewModel(listenedThisWeek = flowOf(6.hours + 40.minutes))

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val library = awaitItem()
        val listened = library.listenedThisWeek ?: awaitItem().listenedThisWeek
        assertEquals(expected = 6.hours + 40.minutes, actual = listened)
      }
  }

  @Test
  fun `the time of this week not loaded yet, open the library, the library shows without it`() =
    runTest {
      val viewModel = viewModel(listenedThisWeek = emptyFlow())

      backgroundScope
        .launchStartedMolecule {
          viewModel.state()
        }
        .test {
          assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
          val state = awaitItem()
          assertEquals(expected = null, actual = state.listenedThisWeek)
          assert(state != BookOverviewViewState.Loading)
        }
    }

  @Test
  fun `library, Voice never counted any listening, the line doesn't open the screen`() = runTest {
    val viewModel = viewModel()

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = null, actual = awaitItem().listenedThisWeek)
      }
  }

  @Test
  fun `library, tap the line, the screen opens`() {
    val navigator = mockk<Navigator>(relaxUnitFun = true)

    viewModel(navigator = navigator).onListeningClick()

    verify(exactly = 1) { navigator.goTo(Destination.ListeningStats) }
  }

  @Test
  fun `hidden books leave the library and still count for the filter`() = runTest {
    val hidden = book(name = "Hidden", time = 1_000, hidden = true)
    val visible = book(name = "Visible", time = 1_000)
    val viewModel = viewModel(books = listOf(hidden, visible), currentBookId = hidden.id)

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(
          expected = listOf(visible.id.value),
          actual = state.keys(BookCategory.CURRENT),
        )
        assertEquals(expected = null, actual = state.hero)
        assertEquals(expected = null, actual = state.playButtonState)
        assertEquals(expected = 1, actual = state.inProgressCount)
        assertEquals(expected = 1, actual = state.hiddenBookCount)
      }
  }

  @Test
  fun `a stack counts a hidden book of its series`() = runTest {
    val books =
      listOf(
        book(series = "Saga", part = "1", status = BookCategory.FINISHED, hidden = true),
        book(series = "Saga", part = "2", time = 1_000),
        book(series = "Saga", part = "3", time = 0),
      )
    val viewModel = viewModel(books = books)

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val stack =
          awaitItem().sections.getValue(BookCategory.CURRENT).single() as LibraryItem.Series
        assertEquals(expected = 3, actual = stack.series.bookCount)
        assertEquals(expected = 1, actual = stack.series.finishedCount)
        assertEquals(expected = listOf(1F, 0.05F, 0F), actual = stack.series.progress)
        assertEquals(expected = books.drop(1).map { it.id }, actual = stack.series.bookIds)
      }
  }

  @Test
  fun `a library with only hidden books isn't empty`() = runTest {
    val viewModel = viewModel(books = listOf(book(hidden = true)))

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(expected = false, actual = state.showEmptyLibrary)
        assertEquals(expected = true, actual = state.showSearchIcon)
        assertEquals(expected = emptyMap(), actual = state.sections)
      }
  }

  @Test
  fun `showing hidden books brings them back with a label`() = runTest {
    val hidden = book(name = "Hidden", time = 1_000, hidden = true)
    val store = Store(false)
    val viewModel = viewModel(books = listOf(hidden), showHiddenBooksStore = store)

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = emptyMap(), actual = awaitItem().sections)

        viewModel.onShowHiddenBooksChange(true)

        val state = awaitItem()
        assertEquals(expected = true, actual = state.showHiddenBooks)
        assertEquals(expected = true, actual = state.book(hidden.id).hidden)
        assertEquals(expected = true, actual = store.data.first())
      }
  }

  @Test
  fun `undo shows the hidden book again`() = runTest {
    val book = book(hidden = true)
    val repo =
      mockk<BookRepository> {
        every { flow() } returns MutableStateFlow(emptyList())
        coEvery { updateCustomMetadata(book.id, any()) } just Runs
      }
    val viewModel = viewModel(repo = repo)

    viewModel.onUndoHide(listOf(book.id))

    val update = slot<(CustomMetadata) -> CustomMetadata>()
    coVerify { repo.updateCustomMetadata(book.id, capture(update)) }
    assertEquals(expected = false, actual = update.captured(book.custom).hidden)
  }

  @Test
  fun `with hidden books shown, a stack whose books are all hidden is marked hidden`() = runTest {
    val hiddenSeries =
      listOf(
        book(series = "Saga", time = 0, hidden = true),
        book(series = "Saga", time = 0, hidden = true),
      )
    val partlyHidden =
      listOf(book(series = "Other", time = 0, hidden = true), book(series = "Other", time = 0))
    val viewModel =
      viewModel(
        books = hiddenSeries + partlyHidden,
        showHiddenBooksStore = Store(true),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val stacks =
          awaitItem()
            .sections
            .getValue(BookCategory.NOT_STARTED)
            .filterIsInstance<LibraryItem.Series>()
            .associate { it.series.name to it.series.hidden }
        assertEquals(expected = mapOf("Other" to false, "Saga" to true), actual = stacks)
      }
  }

  @Test
  fun `without books that aren't downloaded, the library keeps the ones on the device`() = runTest {
    val local = book(time = 0)
    val streamed = book(time = 0, id = BookId("abs://item/streamed"))
    val hiddenStreamed = book(time = 0, id = BookId("abs://item/hidden"), hidden = true)
    val downloaded = book(time = 0, id = BookId("abs://item/downloaded"))
    val downloading = book(time = 0, id = BookId("abs://item/downloading"))
    val freeBook = book(time = 0, id = BookId("podcast://series/free"))
    val downloadedFreeBook = book(time = 0, id = BookId("podcast://series/downloaded"))
    val store = Store(true)
    val viewModel =
      viewModel(
        books =
          listOf(
            local,
            streamed,
            hiddenStreamed,
            downloaded,
            downloading,
            freeBook,
            downloadedFreeBook,
          ),
        downloadStates =
          flowOf(
            mapOf(
              downloaded.id to BookDownloadState.Downloaded(bytes = 2),
              downloadedFreeBook.id to BookDownloadState.Downloaded(bytes = 2),
              downloading.id to
                BookDownloadState.Downloading(
                  progress = 0.5F,
                  downloadedBytes = 1,
                  totalBytes = 2,
                  waitingFor = null,
                ),
            ),
          ),
        showNotDownloadedBooksStore = store,
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(expected = 3, actual = state.notDownloadedBookCount)
        assertEquals(expected = 1, actual = state.hiddenBookCount)
        assertEquals(expected = 6, actual = state.keys(BookCategory.NOT_STARTED).size)

        viewModel.onShowNotDownloadedBooksChange(false)

        val filtered = awaitItem()
        assertEquals(
          expected = setOf(local.id.value, downloaded.id.value, downloadedFreeBook.id.value),
          actual = filtered.keys(BookCategory.NOT_STARTED).toSet(),
        )
        assertEquals(expected = 0, actual = filtered.hiddenBookCount)
        assertEquals(expected = false, actual = store.data.first())
      }
  }

  @Test
  fun `a home server that is unreachable does not ask for sign-in`() = runTest {
    val book = serverBook("library")
    connection.value = connected
    every { serverLibrary.unavailableBooks } returns flowOf(setOf(book.id))
    viewModel(books = listOf(book)).stateIn(backgroundScope).test {
      assertEquals(BookOverviewViewState.Loading, awaitItem())
      assertEquals(false, awaitItem().showSignInToSync)
    }
  }

  @Test
  fun `a downloaded book keeps playing when the server requires sign-in again`() = runTest {
    val book = serverBook("library")
    connection.value = connected
    val playing = PlayStateManager(MutableStateFlow(PlayStateManager.PlayState.Playing(book.id)))
    val model =
      viewModel(
        books = listOf(book),
        currentBookId = book.id,
        playStateManager = playing,
        downloadStates = flowOf(mapOf(book.id to BookDownloadState.Downloaded(bytes = 1))),
      )
    model.stateIn(backgroundScope).test {
      assertEquals(BookOverviewViewState.Loading, awaitItem())
      assertEquals(false, awaitItem().showSignInToSync)
      connection.value = connected.copy(needsLogin = true)
      val state = awaitItem()
      assertEquals(true, state.showSignInToSync)
      assertEquals(BookOverviewViewState.PlayButtonState.Playing, state.playButtonState)
    }
  }

  @Test
  fun `sign in to sync opens sign-in for the connected account and keeps the row until success`() =
    runTest {
      connection.value = connected.copy(needsLogin = true)
      val navigator = mockk<Navigator>(relaxUnitFun = true)
      val model = viewModel(navigator = navigator)
      model.stateIn(backgroundScope).test {
        assertEquals(BookOverviewViewState.Loading, awaitItem())
        assertEquals(true, awaitItem().showSignInToSync)
        model.onSignInToSync()
        verify { navigator.goTo(Destination.AudiobookshelfLogin(Origin.Default, renew = true)) }
        expectNoEvents()
        connection.value = connected
        assertEquals(false, awaitItem().showSignInToSync)
      }
    }

  @Test
  fun `signing out removes the sign-in row`() = runTest {
    connection.value = connected.copy(needsLogin = true)
    viewModel().stateIn(backgroundScope).test {
      assertEquals(BookOverviewViewState.Loading, awaitItem())
      assertEquals(true, awaitItem().showSignInToSync)
      connection.value = null
      assertEquals(false, awaitItem().showSignInToSync)
    }
  }

  @Test
  fun `a library with server books waits for their downloads`() = runTest {
    val downloadStates = MutableStateFlow<Map<BookId, BookDownloadState>?>(null)
    val downloaded = book(time = 0, id = BookId("abs://item/downloaded"))
    val viewModel =
      viewModel(
        books = listOf(downloaded),
        downloadStates = downloadStates.filterNotNull(),
        showNotDownloadedBooksStore = Store(false),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())

        downloadStates.value = mapOf(downloaded.id to BookDownloadState.Downloaded(bytes = 1))

        val state = awaitItem()
        assertEquals(
          expected = listOf(downloaded.id.value),
          actual = state.keys(BookCategory.NOT_STARTED),
        )
        assertEquals(expected = false, actual = state.showNotDownloadedBooksSwitch)
      }
  }

  @Test
  fun `the current book stays when books that aren't downloaded are filtered out`() = runTest {
    val current = book(id = BookId("abs://item/current"))
    val viewModel =
      viewModel(
        books = listOf(current),
        currentBookId = current.id,
        showNotDownloadedBooksStore = Store(false),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(expected = current.id, actual = state.hero?.value?.id)
        assertEquals(expected = 0, actual = state.notDownloadedBookCount)
      }
  }

  @Test
  fun `the continue listening card follows the download of its book`() = runTest {
    val current = book(id = BookId("abs://item/current"))
    val downloadStates =
      MutableStateFlow<Map<BookId, BookDownloadState>>(
        mapOf(current.id to BookDownloadState.Failed),
      )
    val viewModel =
      viewModel(
        books = listOf(current),
        currentBookId = current.id,
        downloadStates = downloadStates,
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = DownloadBadge.Failed, actual = awaitItem().hero?.value?.download)

        downloadStates.value = mapOf(current.id to BookDownloadState.Downloaded(bytes = 1))

        assertEquals(expected = null, actual = awaitItem().hero?.value?.download)
      }
  }

  @Test
  fun `the download of another book leaves the continue listening card as it is`() = runTest {
    val current = book(id = BookId("abs://item/current"))
    val other = book(id = BookId("abs://item/other"))
    val downloadStates = MutableStateFlow<Map<BookId, BookDownloadState>>(emptyMap())
    val viewModel =
      viewModel(
        books = listOf(current, other),
        currentBookId = current.id,
        downloadStates = downloadStates,
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val hero = awaitItem().hero

        downloadStates.value = mapOf(other.id to BookDownloadState.Downloaded(bytes = 1))

        val state = awaitItem()
        assertEquals(expected = 0, actual = state.notDownloadedBookCount)
        assertSame(expected = hero, actual = state.hero)
      }
  }

  @Test
  fun `a long press on a stack offers its actions`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel = viewModel(navigator = navigator)

    viewModel.onSeriesLongClick("Saga")

    verify {
      navigator.goTo(Destination.SeriesActions("Saga"))
    }
  }

  @Test
  fun `a stack opens its series`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel = viewModel(navigator = navigator)

    viewModel.onSeriesClick("Saga")

    verify {
      navigator.goTo(Destination.Series("Saga"))
    }
  }

  @Test
  fun `grouped by author, each author is one entry below current`() = runTest {
    val started = book(author = "Lena Morgan", time = 1_000)
    val notStarted = book(author = "Lena Morgan", time = 0)
    val finished = book(author = "Lena Morgan", status = BookCategory.FINISHED)
    val noAuthor = book(author = null, time = 0)
    val store = Store(LibraryGrouping.Series)
    val viewModel =
      viewModel(
        books = listOf(started, notStarted, finished, noAuthor),
        libraryGroupingStore = store,
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(
          expected = listOf(notStarted.id.value, noAuthor.id.value).sorted(),
          actual = awaitItem().keys(BookCategory.NOT_STARTED).sorted(),
        )

        viewModel.onGroupingChange(LibraryGrouping.Author)

        val state = awaitItem()
        assertEquals(expected = LibraryGrouping.Author, actual = state.grouping)
        assertEquals(expected = LibraryGrouping.Author, actual = store.data.first())
        assertEquals(
          expected = listOf(started.id.value),
          actual = state.keys(BookCategory.CURRENT),
        )
        assertEquals(
          expected = listOf("author:NOT_STARTED:lenamorgan", "author:NOT_STARTED:"),
          actual = state.keys(BookCategory.NOT_STARTED),
        )
        assertEquals(
          expected = listOf("author:FINISHED:lenamorgan"),
          actual = state.keys(BookCategory.FINISHED),
        )
      }
  }

  @Test
  fun `grouped by author, the book on the continue listening card is in no author entry`() =
    runTest {
      val current = book(author = "Lena Morgan", time = 0)
      val other = book(author = "Nora Whitfield", time = 0)
      val viewModel =
        viewModel(
          books = listOf(current, other),
          currentBookId = current.id,
          libraryGroupingStore = Store(LibraryGrouping.Author),
        )

      backgroundScope
        .launchStartedMolecule {
          viewModel.state()
        }
        .test {
          assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
          assertEquals(
            expected = listOf("author:NOT_STARTED:norawhitfield"),
            actual = awaitItem().keys(BookCategory.NOT_STARTED),
          )
        }
    }

  @Test
  fun `an author opens their screen`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel = viewModel(navigator = navigator)

    viewModel.onAuthorClick("Lena Morgan")
    viewModel.onAuthorClick(null)

    verify {
      navigator.goTo(Destination.Author("Lena Morgan"))
      navigator.goTo(Destination.Author(null))
    }
  }

  @Test
  fun `a long press on an author offers the actions for the books of the entry`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel = viewModel(navigator = navigator)
    val first = BookId("first")
    val second = BookId("second")

    viewModel.onAuthorLongClick(
      AuthorEntryViewState(
        key = "lenamorgan",
        name = "Lena Morgan",
        covers = emptyList(),
        seriesCount = 0,
        bookCount = 2,
        category = BookCategory.CURRENT,
        bookIds = listOf(first, second),
      ),
    )

    verify {
      navigator.goTo(Destination.AuthorActions("Lena Morgan", listOf(first, second)))
    }
  }

  @Test
  fun `current book id is dropped when the book is no longer in the library`() = runTest {
    val book = book(name = "Present", time = 1_000)
    val viewModel = viewModel(books = listOf(book), currentBookId = BookId("removed"))

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = null, actual = awaitItem().currentBookId)
      }
  }

  @Test
  fun `a library without books shows that no books were found`() = runTest {
    val viewModel = viewModel()

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = true, actual = awaitItem().showEmptyLibrary)
      }
  }

  @Test
  fun `an empty library shows that no books were found only once scanning is done`() = runTest {
    val scanning = MutableStateFlow(true)
    val viewModel = viewModel(scanning = scanning)

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        assertEquals(expected = false, actual = expectMostRecentItem().showEmptyLibrary)
        scanning.value = false
        assertEquals(expected = true, actual = awaitItem().showEmptyLibrary)
      }
  }

  @Test
  fun `an empty library is tracked`() = runTest {
    val viewModel = viewModel()

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = true, actual = awaitItem().showEmptyLibrary)
        testScheduler.runCurrent()
      }

    coVerify { emptyLibraryTracker.track() }
  }

  @Test
  fun `a hidden source leaves the library`() = runTest {
    every { serverLibrary.libraries } returns
      flowOf(listOf(PickedLibrary("mine", "Mine"), PickedLibrary("kids", "Kids")))
    val mine = serverBook(libraryId = "mine")
    val kids = serverBook(libraryId = "kids")
    val hiddenKids = serverBook(libraryId = "kids", hidden = true)
    val kidsSource = LibrarySource.ServerLibrary("kids")
    val viewModel =
      viewModel(
        books = listOf(mine, kids, hiddenKids),
        currentBookId = kids.id,
        hiddenSourcesStore = Store(setOf(kidsSource)),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(expected = listOf(mine.id.value), actual = state.keys(BookCategory.CURRENT))
        assertEquals(expected = null, actual = state.hero)
        assertEquals(expected = 0, actual = state.hiddenBookCount)
        assertEquals(
          expected =
            listOf(
              LibrarySourceViewState(
                LibrarySource.ServerLibrary("mine"),
                name = "Mine",
                shown = true,
              ),
              LibrarySourceViewState(kidsSource, name = "Kids", shown = false),
            ),
          actual = state.sources,
        )
      }
  }

  @Test
  fun `open an added book or series once even when its feed is hidden`() = runTest {
    val navigator = mockk<Navigator>(relaxUnitFun = true)
    val hidden = setOf<LibrarySource>(LibrarySource.RssFeed("berlin"))
    val filters = Store(hidden)
    val id = audioSeriesId("rss/berlin/2")
    rssAdditions.added(id, series = null)
    val model = viewModel(navigator = navigator, hiddenSourcesStore = filters)
    model.addedBooks.test {
      model.onOpenAddition(awaitItem())
      verify { navigator.goTo(Destination.Playback(id)) }
    }

    rssAdditions.added(id, series = "Berlin")
    model.addedBooks.test {
      model.onOpenAddition(awaitItem())
      verify { navigator.goTo(Destination.Series("Berlin")) }
    }
    assertEquals(hidden, filters.data.first())
  }

  @Test
  fun `with three Babylon Berlin books and an Audiobookshelf library the feed chip hides all three`() =
    runTest {
      every { serverLibrary.libraries } returns flowOf(listOf(PickedLibrary("mine", "Mine")))
      val mine = serverBook(libraryId = "mine")
      val seasons = (1..3).map { book(id = audioSeriesId("rss/berlin/$it")) }
      val model = viewModel(books = seasons + mine, feeds = mapOf("berlin" to "Babylon Berlin"))
      val state = model.stateIn(backgroundScope)
      val feed = LibrarySource.RssFeed("berlin")
      val loaded = state.first { it.sections.isNotEmpty() }
      assertEquals(
        listOf(
          LibrarySourceViewState(LibrarySource.ServerLibrary("mine"), "Mine", shown = true),
          LibrarySourceViewState(feed, "Babylon Berlin", shown = true),
        ),
        loaded.sources,
      )
      assertEquals(4, loaded.keys(BookCategory.CURRENT).size)

      model.onSourceChange(feed, show = false)

      val filtered = state.first { it.sources.any { source -> !source.shown } }
      assertEquals(listOf(mine.id.value), filtered.keys(BookCategory.CURRENT))
    }

  @Test
  fun `hide and show season 2 without changing its place or hiding the other seasons`() = runTest {
    val seasons = (1..3).map { book(id = audioSeriesId("rss/berlin/$it"), time = 1_000) }
    val second = seasons[1]
    val repo = libraryRepo(*seasons.toTypedArray())
    val model =
      viewModel(
        repo = repo,
        feeds = mapOf("berlin" to "Babylon Berlin"),
        downloadStates = flowOf(mapOf(second.id to BookDownloadState.Downloaded(bytes = 10))),
      )
    val state = model.stateIn(backgroundScope)
    val loaded = state.first { it.sections.isNotEmpty() }
    assertEquals(emptyList(), loaded.sources)
    assertEquals(false, loaded.showFindMoreFreeBooks)

    model.onSelectionStart(listOf(second.id))
    model.onSelectionHide()

    val hidden = state.first { it.hiddenBookCount == 1 }
    assertEquals(
      listOf(seasons[0].id.value, seasons[2].id.value),
      hidden.keys(BookCategory.CURRENT),
    )
    model.onUndoHide(listOf(second.id))
    val restored = state.first { it.hiddenBookCount == 0 }
    assertEquals(second.toItemViewState(), restored.book(second.id))
    assertEquals(2, restored.notDownloadedBookCount)
    assertEquals(second, repo.get(second.id))
  }

  @Test
  fun `two feeds with the same title can be filtered separately`() = runTest {
    val first = book(id = audioSeriesId("rss/first/all"))
    val second = book(id = audioSeriesId("rss/second/all"))
    val model =
      viewModel(
        books = listOf(first, second),
        feeds = mapOf("first" to "Stories", "second" to "Stories"),
        hiddenSourcesStore = Store(setOf(LibrarySource.RssFeed("first"))),
      )

    val shown = loaded(model)
    assertEquals(2, shown.sources.size)
    assertEquals(listOf(second.id.value), shown.keys(BookCategory.CURRENT))
  }

  @Test
  fun `a single source has no chip`() = runTest {
    every { serverLibrary.libraries } returns flowOf(listOf(PickedLibrary("mine", "Mine")))
    val viewModel = viewModel(books = listOf(serverBook(libraryId = "mine")))

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = emptyList(), actual = awaitItem().sources)
      }
  }

  @Test
  fun `every source can be hidden`() = runTest {
    every { serverLibrary.libraries } returns
      flowOf(listOf(PickedLibrary("mine", "Mine"), PickedLibrary("kids", "Kids")))
    val viewModel =
      viewModel(
        books = listOf(serverBook(libraryId = "mine"), serverBook(libraryId = "kids")),
        hiddenSourcesStore =
          Store(
            setOf(LibrarySource.ServerLibrary("mine"), LibrarySource.ServerLibrary("kids")),
          ),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(expected = emptyList(), actual = state.sections.values.flatten())
        assertEquals(expected = listOf(false, false), actual = state.sources.map { it.shown })
      }
  }

  @Test
  fun `a book from a removed library shows`() = runTest {
    every { serverLibrary.libraries } returns
      flowOf(listOf(PickedLibrary("mine", "Mine"), PickedLibrary("kids", "Kids")))
    val removed = serverBook(libraryId = "removed")
    val viewModel =
      viewModel(
        books = listOf(removed),
        hiddenSourcesStore = Store(setOf(LibrarySource.ServerLibrary("removed"))),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(
          expected = listOf(removed.id.value),
          actual = awaitItem().keys(BookCategory.CURRENT),
        )
      }
  }

  @Test
  fun `switching a source hides and shows it`() = runTest {
    every { serverLibrary.libraries } returns
      flowOf(listOf(PickedLibrary("mine", "Mine"), PickedLibrary("kids", "Kids")))
    val kids = LibrarySource.ServerLibrary("kids")
    val store = Store<Set<LibrarySource>>(emptySet())
    val viewModel = viewModel(hiddenSourcesStore = store)

    viewModel.onSourceChange(kids, show = false)
    assertEquals(expected = setOf(kids), actual = store.data.first())

    viewModel.onSourceChange(kids, show = true)
    assertEquals(expected = emptySet(), actual = store.data.first())
  }

  @Test
  fun `folders without access show the badge`() = runTest {
    every { audiobookFolders.withoutAccess() } returns
      flowOf(mapOf(FolderType.Root to listOf(mockk<Uri>())))
    val viewModel = viewModel()

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = true, actual = awaitItem().showFolderAccessBadge)
      }
  }

  @Test
  fun `a survey shows its card`() = runTest {
    val viewModel = viewModel(books = listOf(book()), survey = survey(remoteUrl = SURVEY_URL))

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        assertEquals(expected = true, actual = expectMostRecentItem().showSurveyCard)
      }
  }

  @Test
  fun `an empty library hides the survey card`() = runTest {
    val viewModel = viewModel(survey = survey(remoteUrl = SURVEY_URL))

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        val state = expectMostRecentItem()
        assertEquals(expected = true, actual = state.showEmptyLibrary)
        assertEquals(expected = false, actual = state.showSurveyCard)
      }
  }

  @Test
  fun `taking the survey opens it with the app info and hides the card`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel =
      viewModel(
        books = listOf(book()),
        navigator = navigator,
        survey = survey(remoteUrl = SURVEY_URL),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        assertEquals(expected = true, actual = expectMostRecentItem().showSurveyCard)

        viewModel.onSurveyClick()
        testScheduler.runCurrent()

        assertEquals(expected = false, actual = expectMostRecentItem().showSurveyCard)
      }
    verify {
      navigator.goTo(
        Destination.Website(
          "$SURVEY_URL?app_version=1.2.3&source=org.fdroid.fdroid&days_installed=14",
        ),
      )
    }
  }

  @Test
  fun `dismissing the survey hides the card`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel =
      viewModel(
        books = listOf(book()),
        navigator = navigator,
        survey = survey(remoteUrl = SURVEY_URL),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        assertEquals(expected = true, actual = expectMostRecentItem().showSurveyCard)

        viewModel.onSurveyDismiss()
        testScheduler.runCurrent()

        assertEquals(expected = false, actual = expectMostRecentItem().showSurveyCard)
      }
    verify(exactly = 0) {
      navigator.goTo(any())
    }
  }

  @Test
  fun `a book finished yesterday, open the library, the letter shows the hours`() = runTest {
    val analytics = mockk<Analytics>(relaxUnitFun = true)
    val viewModel =
      viewModel(
        books = listOf(book()),
        supportCard = supportCard(analytics = analytics),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        assertEquals(
          expected = 12,
          actual = expectMostRecentItem().supportCardHours,
        )
      }
    verify(exactly = 1) {
      analytics.event("support_card", mapOf("action" to "show", "kind" to "letter"))
    }
  }

  @Test
  fun `a survey waits and a book finished yesterday, open the library, only the survey card shows`() =
    runTest {
      val analytics = mockk<Analytics>(relaxUnitFun = true)
      val viewModel =
        viewModel(
          books = listOf(book()),
          survey = survey(remoteUrl = SURVEY_URL),
          supportCard = supportCard(analytics = analytics),
        )

      backgroundScope
        .launchStartedMolecule {
          viewModel.state()
        }
        .test {
          testScheduler.runCurrent()
          val state = expectMostRecentItem()
          assertEquals(expected = true, actual = state.showSurveyCard)
          assertEquals(expected = null, actual = state.supportCardHours)
        }
      verify(exactly = 0) { analytics.event(any(), any()) }
    }

  @Test
  fun `a book finished yesterday, an empty library, no support card`() = runTest {
    val viewModel = viewModel(supportCard = supportCard())

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        val state = expectMostRecentItem()
        assertEquals(expected = true, actual = state.showEmptyLibrary)
        assertEquals(expected = null, actual = state.supportCardHours)
      }
  }

  @Test
  fun `the letter, tap Buy Paul a tea, the support screen opens and the card goes`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel =
      viewModel(
        books = listOf(book()),
        navigator = navigator,
        supportCard = supportCard(),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        assertNotNull(expectMostRecentItem().supportCardHours)

        viewModel.onSupportCardClick()
        testScheduler.runCurrent()

        assertEquals(expected = null, actual = expectMostRecentItem().supportCardHours)
      }
    verify(exactly = 1) { navigator.goTo(Destination.SupportVoice) }
  }

  @Test
  fun `the letter, tap No thanks, the card goes`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel =
      viewModel(
        books = listOf(book()),
        navigator = navigator,
        supportCard = supportCard(),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        testScheduler.runCurrent()
        assertNotNull(expectMostRecentItem().supportCardHours)

        viewModel.onSupportCardDismiss()
        testScheduler.runCurrent()

        assertEquals(expected = null, actual = expectMostRecentItem().supportCardHours)
      }
    verify(exactly = 0) { navigator.goTo(any()) }
  }

  @Test
  fun `show folders opens the folders`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel = viewModel(navigator = navigator)

    viewModel.onShowFoldersClick()

    verify {
      navigator.goTo(Destination.FolderPicker)
    }
  }

  @Test
  fun `search click opens the search`() = runTest {
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel = viewModel(navigator = navigator)

    viewModel.onSearchClick()

    verify {
      navigator.goTo(Destination.LibrarySearch)
    }
  }

  @Test
  fun `a request from the book actions starts selecting the book`() = runTest {
    val book = book(time = 0)
    val requests = BookSelectionRequests()
    val viewModel = viewModel(books = listOf(book), bookSelectionRequests = requests)
    val state = viewModel.stateIn(backgroundScope)
    backgroundScope.launch(testDispatcher) {
      viewModel.selectionRequests.collect(viewModel::onSelectionStart)
    }

    requests.select(listOf(book.id))

    assertEquals(setOf(book.id), state.first { it.selection != null }.selection?.ids)
  }

  @Test
  fun `a tap on a stack selects all its books, and removing the last book ends selecting`() =
    runTest {
      val first = book(series = "Saga", time = 0)
      val second = book(series = "Saga", time = 0)
      val single = book(time = 0)
      val viewModel = viewModel(books = listOf(first, second, single))
      val state = viewModel.stateIn(backgroundScope)
      state.first { it.sections.isNotEmpty() }

      viewModel.onSelectionStart(listOf(single.id))
      val stack =
        state.value.sections.values.flatten().filterIsInstance<LibraryItem.Series>().single()
      viewModel.onSelectionToggle(stack.series.bookIds)
      assertEquals(
        expected = setOf(first.id, second.id, single.id),
        actual = state.first { it.selection?.ids?.size == 3 }.selection?.ids,
      )

      viewModel.onSelectionToggle(stack.series.bookIds)
      viewModel.onSelectionToggle(listOf(single.id))
      state.first { it.selection == null }
    }

  @Test
  fun `select all takes the books on screen and leaves out hidden ones`() = runTest {
    val current = book(time = 1_000)
    val other = book(time = 0)
    val hidden = book(time = 0, hidden = true)
    val viewModel = viewModel(books = listOf(current, other, hidden), currentBookId = current.id)
    val state = viewModel.stateIn(backgroundScope)
    state.first { it.hero != null }

    viewModel.onSelectionStart(listOf(other.id))
    viewModel.onSelectAll()

    val selection = state.first { it.selection?.allSelected == true }.selection
    assertEquals(expected = setOf(current.id, other.id), actual = selection?.ids)
  }

  @Test
  fun `hide hides the selected books, ends selecting and offers one undo`() = runTest {
    val first = book(time = 0)
    val second = book(time = 0)
    val repo = libraryRepo(first, second)
    val viewModel = viewModel(repo = repo)
    val state = viewModel.stateIn(backgroundScope)
    val hidden = mutableListOf<HiddenBooks>()
    backgroundScope.launch(testDispatcher) { viewModel.hiddenBooks.collect { hidden += it } }
    state.first { it.sections.isNotEmpty() }

    viewModel.onSelectionStart(listOf(first.id))
    viewModel.onSelectionToggle(listOf(second.id))
    state.first { it.selection?.ids?.size == 2 }
    viewModel.onSelectionHide()

    state.first { it.selection == null && it.hiddenBookCount == 2 }
    assertEquals(
      expected = listOf(HiddenBooks(listOf(first.id, second.id), name = null, series = false)),
      actual = hidden,
    )
  }

  @Test
  fun `a series for device books is set, and undo lets them follow their files again`() = runTest {
    val first = book(series = "Sagaa", time = 0)
    val second = book(series = "Saga", time = 0)
    val repo = libraryRepo(first, second)
    val viewModel = viewModel(repo = repo)
    val state = viewModel.stateIn(backgroundScope)
    val edits = mutableListOf<BooksEdited>()
    backgroundScope.launch(testDispatcher) { viewModel.booksEdited.collect { edits += it } }
    state.first { it.sections.isNotEmpty() }

    viewModel.onSelectionStart(listOf(first.id))
    viewModel.onSelectionToggle(listOf(second.id))
    state.first { it.selection?.ids?.size == 2 }
    viewModel.onSelectionEdit(BookField.Series)
    val edit = state.first { it.selectionEdit != null }.selectionEdit
    assertEquals(expected = "", actual = edit?.value)
    assertEquals(expected = listOf("Saga", "Sagaa"), actual = edit?.suggestions?.map { it.name })

    viewModel.onSelectionEditSave(" Saga ")

    assertEquals(
      expected = true,
      actual = state.first { it.selection == null }.selectionEdit?.saved,
    )
    assertEquals(expected = listOf("Saga", "Saga"), actual = repo.all().map { it.series })
    val edited = edits.single()
    assertEquals(expected = 2, actual = edited.count)
    assertEquals(expected = emptySet(), actual = edited.failed)

    viewModel.onUndoEdit(edited)

    assertEquals(expected = listOf(null, null), actual = repo.all().map { it.custom.series })
  }

  @Test
  fun `an author for server books is saved on the server, and failed books stay selected`() =
    runTest {
      val saved = serverBook("library").copyMetadata(author = "Old", series = "Saga", part = "2")
      val failed = serverBook("library")
      coEvery { serverLibrary.updateBook(saved.id, any()) } returns ServerEdit.Saved
      coEvery { serverLibrary.updateBook(failed.id, any()) } returns ServerEdit.Failed
      val repo = libraryRepo(saved, failed)
      val viewModel = viewModel(repo = repo)
      val state = viewModel.stateIn(backgroundScope)
      val edits = mutableListOf<BooksEdited>()
      backgroundScope.launch(testDispatcher) { viewModel.booksEdited.collect { edits += it } }
      state.first { it.sections.isNotEmpty() }

      viewModel.onSelectionStart(listOf(saved.id))
      viewModel.onSelectionToggle(listOf(failed.id))
      state.first { it.selection?.ids?.size == 2 }
      viewModel.onSelectionEdit(BookField.Author)
      state.first { it.selectionEdit != null }
      viewModel.onSelectionEditSave("New")
      state.first { it.selectionEdit?.saved == true }

      coVerify {
        val _ = serverLibrary.updateBook(saved.id, ServerBookEdit(author = "New"))
      }
      val edited = edits.single()
      assertEquals(expected = 1, actual = edited.count)
      assertEquals(expected = setOf(failed.id), actual = edited.failed)
      assertEquals(expected = setOf(failed.id), actual = state.value.selection?.ids)

      viewModel.onUndoEdit(edited)

      coVerify {
        val _ = serverLibrary.updateBook(saved.id, ServerBookEdit(author = "Old"))
      }
      coVerify(exactly = 0) {
        val _ = serverLibrary.updateBook(failed.id, ServerBookEdit(author = null))
      }
    }

  @Test
  fun `after the server declines a book, the others are not sent and the listener learns why`() =
    runTest {
      val first = serverBook("library")
      val second = serverBook("library")
      coEvery { serverLibrary.updateBook(any(), any()) } returns ServerEdit.NotAllowed
      val viewModel = viewModel(repo = libraryRepo(first, second))
      val state = viewModel.stateIn(backgroundScope)
      val edits = mutableListOf<BooksEdited>()
      backgroundScope.launch(testDispatcher) { viewModel.booksEdited.collect { edits += it } }
      state.first { it.sections.isNotEmpty() }

      viewModel.onSelectionStart(listOf(first.id, second.id))
      viewModel.onSelectionEdit(BookField.Author)
      state.first { it.selectionEdit != null }
      viewModel.onSelectionEditSave("New")
      state.first { it.selectionEdit?.saved == true }

      val edited = edits.single()
      assertEquals(expected = setOf(first.id, second.id), actual = edited.failed)
      assertEquals(expected = true, actual = edited.notAllowed)
      coVerify(exactly = 1) {
        val _ = serverLibrary.updateBook(any(), any())
      }
    }

  @Test
  fun `an undo that fails on the server selects the books it left, with no undo of its own`() =
    runTest {
      val book = serverBook("library")
      coEvery { serverLibrary.updateBook(book.id, any()) } returns
        ServerEdit.Saved andThen
        ServerEdit.Failed
      val viewModel = viewModel(repo = libraryRepo(book))
      val state = viewModel.stateIn(backgroundScope)
      val edits = mutableListOf<BooksEdited>()
      backgroundScope.launch(testDispatcher) { viewModel.booksEdited.collect { edits += it } }
      state.first { it.sections.isNotEmpty() }

      viewModel.onSelectionStart(listOf(book.id))
      viewModel.onSelectionEdit(BookField.Series)
      state.first { it.selectionEdit != null }
      viewModel.onSelectionEditSave("Saga")
      state.first { it.selectionEdit?.saved == true }
      viewModel.onUndoEdit(edits.single())

      val undone = edits.last()
      assertEquals(expected = setOf(book.id), actual = undone.failed)
      assertEquals(expected = 0, actual = undone.count)
      assertEquals(
        expected = setOf(book.id),
        actual = state.first { it.selection != null }.selection?.ids,
      )
    }

  @Test
  fun `a second edit while the sheet is open keeps the first`() = runTest {
    val book = book(time = 0)
    val viewModel = viewModel(repo = libraryRepo(book))
    val state = viewModel.stateIn(backgroundScope)
    state.first { it.sections.isNotEmpty() }

    viewModel.onSelectionStart(listOf(book.id))
    viewModel.onSelectionEdit(BookField.Series)
    state.first { it.selectionEdit != null }
    viewModel.onSelectionEdit(BookField.Author)

    assertEquals(expected = BookField.Series, actual = state.value.selectionEdit?.field)
  }

  @Test
  fun `selecting ends for good once the selected books leave the library`() = runTest {
    val book = book(time = 0)
    val other = book(time = 0)
    val repo = libraryRepo(book, other)
    val viewModel = viewModel(repo = repo)
    val state = viewModel.stateIn(backgroundScope)
    state.first { it.sections.isNotEmpty() }

    viewModel.onSelectionStart(listOf(book.id))
    state.first { it.selection != null }
    repo.updateCustomMetadata(book.id) { it.copy(hidden = true) }
    state.first { it.selection == null }
    repo.updateCustomMetadata(book.id) { it.copy(hidden = false) }

    assertEquals(
      expected = null,
      actual = state.first { it.sections.values.flatten().size == 2 }.selection,
    )
  }

  @Test
  fun `a selected book that leaves the library doesn't come back selected`() = runTest {
    val book = book(time = 0)
    val other = book(time = 0)
    val repo = libraryRepo(book, other)
    val viewModel = viewModel(repo = repo)
    val state = viewModel.stateIn(backgroundScope)
    state.first { it.sections.isNotEmpty() }

    viewModel.onSelectionStart(listOf(book.id, other.id))
    state.first { it.selection?.ids?.size == 2 }
    repo.updateCustomMetadata(book.id) { it.copy(hidden = true) }
    state.first { it.selection?.ids == setOf(other.id) }
    repo.updateCustomMetadata(book.id) { it.copy(hidden = false) }

    assertEquals(
      expected = setOf(other.id),
      actual = state.first { it.sections.values.flatten().size == 2 }.selection?.ids,
    )
  }

  @Test
  fun `the undo of a server book sends what the server had, not a local edit`() = runTest {
    val serverBook = serverBook("library").copyMetadata(author = "Server")
    val book = serverBook.copy(custom = serverBook.custom.copy(author = "Local"))
    coEvery { serverLibrary.updateBook(book.id, any()) } returns ServerEdit.Saved
    val repo = libraryRepo(book)
    val viewModel = viewModel(repo = repo)
    val state = viewModel.stateIn(backgroundScope)
    val edits = mutableListOf<BooksEdited>()
    backgroundScope.launch(testDispatcher) { viewModel.booksEdited.collect { edits += it } }
    state.first { it.sections.isNotEmpty() }

    viewModel.onSelectionStart(listOf(book.id))
    viewModel.onSelectionEdit(BookField.Author)
    state.first { it.selectionEdit != null }
    viewModel.onSelectionEditSave("New")
    state.first { it.selectionEdit?.saved == true }
    viewModel.onUndoEdit(edits.single())

    coVerify {
      val _ = serverLibrary.updateBook(book.id, ServerBookEdit(author = "Server"))
    }
  }

  @Test
  fun `a series for server books keeps their part`() = runTest {
    val book = serverBook("library").copyMetadata(series = null, part = "3")
    coEvery { serverLibrary.updateBook(book.id, any()) } returns ServerEdit.Saved
    val repo = libraryRepo(book)
    val viewModel = viewModel(repo = repo)
    val state = viewModel.stateIn(backgroundScope)
    val edits = mutableListOf<BooksEdited>()
    backgroundScope.launch(testDispatcher) { viewModel.booksEdited.collect { edits += it } }
    state.first { it.sections.isNotEmpty() }

    viewModel.onSelectionStart(listOf(book.id))
    viewModel.onSelectionEdit(BookField.Series)
    state.first { it.selectionEdit != null }
    viewModel.onSelectionEditSave("Saga")
    state.first { it.selectionEdit?.saved == true }
    viewModel.onUndoEdit(edits.single())

    coVerify {
      val _ = serverLibrary.updateBook(book.id, ServerBookEdit(series = "Saga", part = "3"))
    }
    // format: the server has no "follow the files", so the undo takes the series off
    coVerify {
      val _ = serverLibrary.updateBook(book.id, ServerBookEdit(series = "", part = "3"))
    }
  }

  @Test
  fun `book 2 of 3 completed, open the library, continue listening shows book 3 with up next`() =
    runTest {
      val first = book(series = "Saga", part = "1", status = BookCategory.FINISHED)
      val second = book(series = "Saga", part = "2", status = BookCategory.FINISHED)
      val third = book(series = "Saga", part = "3", time = 0)
      val viewModel = viewModel(books = listOf(first, second, third), currentBookId = second.id)

      backgroundScope
        .launchStartedMolecule {
          viewModel.state()
        }
        .test {
          assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
          val state = awaitItem()
          assertEquals(expected = third.toItemViewState(), actual = state.hero?.value)
          assertEquals(expected = true, actual = state.upNext)
          assertEquals(expected = listOf("series:saga"), actual = state.keys(BookCategory.CURRENT))
        }
    }

  @Test
  fun `the last book of a series ends, continue listening keeps it`() = runTest {
    val first = book(series = "Saga", part = "1", status = BookCategory.FINISHED)
    val second = book(series = "Saga", part = "2", status = BookCategory.FINISHED)
    val viewModel = viewModel(books = listOf(first, second), currentBookId = second.id)

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(expected = second.id, actual = state.hero?.value?.id)
        assertEquals(expected = false, actual = state.upNext)
      }
  }

  @Test
  fun `up next in the library, hide completed book 2, continue listening still shows book 3`() =
    runTest {
      val second = book(series = "Saga", part = "2", status = BookCategory.FINISHED, hidden = true)
      val third = book(series = "Saga", part = "3", time = 0)
      val viewModel = viewModel(books = listOf(second, third), currentBookId = second.id)

      backgroundScope
        .launchStartedMolecule {
          viewModel.state()
        }
        .test {
          assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
          val state = awaitItem()
          assertEquals(expected = third.id, actual = state.hero?.value?.id)
          assertEquals(expected = true, actual = state.upNext)
          assertEquals(
            expected = BookOverviewViewState.PlayButtonState.Paused,
            actual = state.playButtonState,
          )
        }
    }

  @Test
  fun `the completed book shows in completed when only the card shows its next book`() = runTest {
    val second = book(series = "Saga", part = "2", status = BookCategory.FINISHED)
    val third = book(series = "Saga", part = "3", time = 0, id = BookId("abs://item/third"))
    val viewModel =
      viewModel(
        books = listOf(second, third),
        currentBookId = second.id,
        showNotDownloadedBooksStore = Store(false),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val state = awaitItem()
        assertEquals(expected = third.id, actual = state.hero?.value?.id)
        assertEquals(
          expected = mapOf(BookCategory.FINISHED to listOf(second.id.value)),
          actual = state.sections.mapValues { (_, items) -> items.map { it.key } },
        )
      }
  }

  @Test
  fun `up next in the library, tap play, book 3 starts`() = runTest {
    val second = book(series = "Saga", part = "2", status = BookCategory.FINISHED)
    val third = book(series = "Saga", part = "3", time = 0)
    val playerController = mockk<PlayerController>(relaxUnitFun = true)
    val viewModel =
      viewModel(
        books = listOf(second, third),
        currentBookId = second.id,
        playerController = playerController,
      )

    viewModel.onPlayClick(third.id)

    verify(exactly = 1) { playerController.playPause(third.id) }
  }

  @Test
  fun `continue listening, tap play, the current book plays or pauses`() = runTest {
    val book = book(time = 1_000)
    val playerController = mockk<PlayerController>(relaxUnitFun = true)
    val viewModel =
      viewModel(books = listOf(book), currentBookId = book.id, playerController = playerController)

    viewModel.onPlayClick(book.id)

    verify(exactly = 1) { playerController.playPause(book.id) }
  }

  @Test
  fun `pausing in the last seconds keeps the current book on the card`() = runTest {
    val second =
      book(
        chapters = listOf(chapter(duration = 20_000)),
        series = "Saga",
        part = "2",
        time = 17_000,
      )
    val third = book(series = "Saga", part = "3", time = 0)
    val playState =
      MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Playing(second.id))
    val viewModel =
      viewModel(
        books = listOf(second, third),
        currentBookId = second.id,
        playStateManager = PlayStateManager(playState),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        val playing = awaitItem()
        assertEquals(expected = second.id, actual = playing.hero?.value?.id)
        assertEquals(expected = false, actual = playing.upNext)

        playState.value = PlayStateManager.PlayState.Paused

        val stopped = awaitItem()
        assertEquals(expected = second.id, actual = stopped.hero?.value?.id)
        assertEquals(expected = false, actual = stopped.upNext)
      }
  }

  @Test
  fun `the current book of a series, mark it as completed, continue listening shows the next book with up next`() =
    runTest {
      val second = book(series = "Saga", part = "2", time = 1_000)
      val third = book(series = "Saga", part = "3", time = 0)
      val books = MutableStateFlow(listOf(second, third))
      val viewModel =
        viewModel(currentBookId = second.id, repo = mockk { every { flow() } returns books })

      backgroundScope
        .launchStartedMolecule {
          viewModel.state()
        }
        .test {
          assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
          val current = awaitItem()
          assertEquals(expected = second.id, actual = current.hero?.value?.id)
          assertEquals(expected = false, actual = current.upNext)

          books.value = listOf(second.update { it.copy(status = BookCategory.FINISHED) }, third)

          val completed = awaitItem()
          assertEquals(expected = third.id, actual = completed.hero?.value?.id)
          assertEquals(expected = true, actual = completed.upNext)
        }
    }

  @Test
  fun `up next in the library, start another book, continue listening shows that book`() = runTest {
    val second = book(series = "Saga", part = "2", status = BookCategory.FINISHED)
    val third = book(series = "Saga", part = "3", time = 0)
    val other = book(time = 1_000)
    val currentBookStore = Store<BookId?>(second.id)
    val viewModel =
      viewModel(books = listOf(second, third, other), currentBookStore = currentBookStore)

    backgroundScope
      .launchStartedMolecule {
        viewModel.state()
      }
      .test {
        assertEquals(expected = BookOverviewViewState.Loading, actual = awaitItem())
        assertEquals(expected = third.id, actual = awaitItem().hero?.value?.id)

        currentBookStore.updateData { other.id }

        val state = awaitItem()
        assertEquals(expected = other.id, actual = state.hero?.value?.id)
        assertEquals(expected = false, actual = state.upNext)
      }
  }

  @Test
  fun `the library shows duration at the start and time left after playback begins`() = runTest {
    val newBook = book(time = 0)
    val started = book(time = 1_000)

    val state = loaded(viewModel(books = listOf(newBook, started)))

    assertEquals(BookTime.Duration("0:20"), state.book(newBook.id).time)
    assertEquals(BookTime.Remaining("0:19"), state.book(started.id).time)
  }

  private fun BookOverviewViewModel.stateIn(
    scope: CoroutineScope,
  ): StateFlow<BookOverviewViewState> = scope.launchStartedMolecule { state() }

  private fun libraryRepo(vararg books: Book): BookRepository {
    val stored = MutableStateFlow(books.toList())
    val repo = mockk<BookRepository>()
    every { repo.flow() } returns stored
    coEvery { repo.all() } answers { stored.value }
    coEvery { repo.get(any()) } answers
      {
        val id = firstArg<BookId>()
        stored.value.find { it.id == id }
      }
    coEvery { repo.updateCustomMetadata(any(), any()) } answers
      {
        val id = firstArg<BookId>()
        val update = secondArg<(CustomMetadata) -> CustomMetadata>()
        stored.value =
          stored.value.map { if (it.id == id) it.copy(custom = update(it.custom)) else it }
      }
    return repo
  }

  private fun Book.copyMetadata(
    author: String? = this.author,
    series: String? = this.series,
    part: String? = this.part,
  ): Book =
    copy(
      content =
        content.copy(
          metadata = content.metadata.copy(author = author, series = series, part = part),
        ),
    )

  private fun BookOverviewViewState.book(bookId: BookId): BookOverviewItemViewState {
    return sections.values
      .flatten()
      .filterIsInstance<LibraryItem.Book>()
      .single { it.id == bookId }
      .state
      .value
  }

  private fun serverBook(
    libraryId: String,
    hidden: Boolean = false,
  ): Book {
    val book = book(id = BookId("abs://item/${Uuid.random()}"), hidden = hidden)
    return book.copy(content = book.content.copy(serverLibraryId = libraryId))
  }

  private fun BookOverviewViewState.keys(category: BookCategory): List<String> {
    return sections.getValue(category).map { it.key }
  }

  private fun viewModel(
    navigator: Navigator = mockk(),
    books: List<Book> = emptyList(),
    currentBookId: BookId? = null,
    currentBookStore: Store<BookId?> = Store(currentBookId),
    playerController: PlayerController = mockk {
      every { livePlaybackStateFlow(any()) } returns flowOf(null)
    },
    playStateManager: PlayStateManager = PlayStateManager(),
    scanning: Flow<Boolean> = MutableStateFlow(false),
    survey: Survey = survey(),
    showHiddenBooksStore: Store<Boolean> = Store(false),
    libraryGroupingStore: Store<LibraryGrouping> = Store(LibraryGrouping.Series),
    showNotDownloadedBooksStore: Store<Boolean> = Store(true),
    downloadStates: Flow<Map<BookId, BookDownloadState>> = flowOf(emptyMap()),
    hiddenSourcesStore: Store<Set<LibrarySource>> = Store(emptySet()),
    repo: BookRepository = mockk {
      every { flow() } returns MutableStateFlow(books)
    },
    bookSelectionRequests: BookSelectionRequests = BookSelectionRequests(),
    listenedThisWeek: Flow<Duration?> = flowOf(null),
    supportCard: SupportCard = supportCard(eligible = false),
    freeBooks: LibraryFreeBooks = freeBooks(),
    hasFreeBooks: Boolean = false,
    feeds: Map<String, String> = emptyMap(),
    inFreeBooksTest: Boolean = false,
    rssEnabled: Boolean = false,
  ): BookOverviewViewModel {
    return BookOverviewViewModel(
      repo = repo,
      mediaScanner =
        mockk<MediaScanTrigger> {
          every { scannerActive } returns scanning
          every { scan(any()) } just Runs
        },
      playStateManager = playStateManager,
      playerController = playerController,
      currentBookStoreDataStore = CurrentBookStore(currentBookStore) { true },
      gridModeStore = GridModeStore(Store(GridMode.LIST)),
      gridCount =
        mockk<GridCount> {
          every { useGridAsDefault() } returns false
        },
      navigator = navigator,
      deviceHasStoragePermissionBug =
        mockk<DeviceHasStoragePermissionBug> {
          every { hasBug } returns MutableStateFlow(false)
        },
      kioskModeFeatureFlag = KioskModeFeatureFlag(MemoryFeatureFlag(false)),
      rssFeeds = RssFeedsFeatureFlag(MemoryFeatureFlag(rssEnabled)),
      dispatcherProvider = dispatcherProvider,
      serverAccount = serverAccount,
      serverLibrary = serverLibrary,
      serverDownloads =
        mockk {
          every { states } returns downloadStates
        },
      audiobookFolders = audiobookFolders,
      emptyLibraryTracker = emptyLibraryTracker,
      survey = survey,
      showHiddenBooksStore = ShowHiddenBooksStore(showHiddenBooksStore),
      libraryGroupingStore = LibraryGroupingStore(libraryGroupingStore),
      showNotDownloadedBooksStore = ShowNotDownloadedBooksStore(showNotDownloadedBooksStore),
      hiddenSourcesStore = HiddenSourcesStore(hiddenSourcesStore),
      bookHider = BookHider(repo),
      bookSelectionRequests = bookSelectionRequests,
      selectedBooksEditor = SelectedBooksEditor(repo, serverLibrary),
      weekListening = weekListening(listenedThisWeek),
      supportCard = supportCard,
      freeBooks = freeBooks,
      freeBookLibrary = freeBookLibrary(hasFreeBooks, feeds),
      rssAdditions = rssAdditions,
      freeBooksExperiment = mockk { every { inTestGroup } returns flowOf(inFreeBooksTest) },
    )
  }

  private fun freeBookLibrary(
    hasFreeBooks: Boolean = false,
    feeds: Map<String, String> = emptyMap(),
  ) =
    mockk<FreeBookLibrary> {
      every { hasBooks } returns flowOf(hasFreeBooks)
      every { rssSources } returns flowOf(feeds)
    }

  private fun freeBooks() =
    mockk<LibraryFreeBooks>(relaxUnitFun = true) { every { removed } returns emptyFlow() }

  private suspend fun TestScope.loaded(viewModel: BookOverviewViewModel): BookOverviewViewState {
    var state = BookOverviewViewState.Loading
    backgroundScope
      .launchStartedMolecule { viewModel.state() }
      .test {
        testScheduler.runCurrent()
        state = expectMostRecentItem()
        cancelAndIgnoreRemainingEvents()
      }
    return state
  }

  @Test
  fun `with own feeds only the greeting opens the sources`() = runTest {
    val navigator = mockk<Navigator>(relaxUnitFun = true)
    val viewModel = viewModel(navigator = navigator, rssEnabled = true)
    val state = loaded(viewModel)

    assertEquals(true, state.showAudioSeries)
    assertEquals(false, state.showFreeBooksStart)
    assertEquals(false, state.showFindMoreFreeBooks)

    viewModel.onAudioSeriesClick()

    verify { navigator.goTo(Destination.FreeBooks(Origin.Default, withSources = true)) }
  }

  @Test
  fun `the shared entry replaces the catalog link at the end of the library`() = runTest {
    val state =
      loaded(viewModel(books = listOf(book(time = 0)), rssEnabled = true, inFreeBooksTest = true))

    assertEquals(true, state.showAudioSeries)
    assertEquals(false, state.showFindMoreFreeBooks)
  }

  @Test
  fun `without own feeds a stale tap cannot open the sources`() = runTest {
    val navigator = mockk<Navigator>(relaxUnitFun = true)
    val viewModel = viewModel(navigator = navigator)

    assertEquals(false, loaded(viewModel).showAudioSeries)
    viewModel.onAudioSeriesClick()

    verify(exactly = 0) { navigator.goTo(any()) }
  }

  @Test
  fun `library with an audio series, scroll down, the row find more free audio series`() = runTest {
    val freeBook = book(time = 0, id = BookId("podcast://series/emma"))
    val viewModel = viewModel(books = listOf(freeBook), hasFreeBooks = true)

    assertEquals(expected = true, actual = loaded(viewModel).showFindMoreFreeBooks)
  }

  @Test
  fun `library with an own folder, without an audio series, scroll down, no row`() = runTest {
    every { audiobookFolders.all() } returns
      flowOf(mapOf(FolderType.SingleFolder to listOf(mockk())))
    val viewModel = viewModel(books = listOf(book(time = 0)))

    assertEquals(expected = false, actual = loaded(viewModel).showFindMoreFreeBooks)
  }

  @Test
  fun `test group, library with own books, without an audio series, scroll down, the row`() =
    runTest {
      every { audiobookFolders.all() } returns
        flowOf(mapOf(FolderType.SingleFolder to listOf(mockk())))
      val viewModel = viewModel(books = listOf(book(time = 0)), inFreeBooksTest = true)

      assertEquals(expected = true, actual = loaded(viewModel).showFindMoreFreeBooks)
    }

  @Test
  fun `test group, library without books, the start offers the free audio series, no row`() =
    runTest {
      val viewModel = viewModel(books = emptyList(), inFreeBooksTest = true)

      val state = loaded(viewModel)

      assertEquals(expected = true, actual = state.showFreeBooksStart)
      assertEquals(expected = false, actual = state.showFindMoreFreeBooks)
    }

  @Test
  fun `test group, after the end of the test, open the library, the audio series and the row stay`() =
    runTest {
      val freeBook = book(time = 0, id = BookId("podcast://series/emma"))
      val viewModel =
        viewModel(
          books = listOf(freeBook),
          hasFreeBooks = true,
        )

      val state = loaded(viewModel)

      assertEquals(expected = true, actual = state.showFindMoreFreeBooks)
      assertEquals(
        expected = listOf(freeBook.id.value),
        actual = state.keys(BookCategory.NOT_STARTED),
      )
    }

  @Test
  fun `library, the only book removed, no folder, find free audio series and choose a folder`() =
    runTest {
      val viewModel = viewModel(inFreeBooksTest = true)

      val state = loaded(viewModel)

      assertEquals(expected = true, actual = state.showEmptyLibrary)
      assertEquals(expected = true, actual = state.showFreeBooksStart)
    }

  @Test
  fun `an empty library with a folder still says that no books were found, in the test group too`() =
    runTest {
      every { audiobookFolders.all() } returns
        flowOf(mapOf(FolderType.SingleFolder to listOf(mockk())))
      val viewModel = viewModel(inFreeBooksTest = true)

      val state = loaded(viewModel)

      assertEquals(expected = true, actual = state.showEmptyLibrary)
      assertEquals(expected = false, actual = state.showFreeBooksStart)
    }

  @Test
  fun `an empty library without a folder is like today outside the test group`() = runTest {
    val viewModel = viewModel()

    val state = loaded(viewModel)

    assertEquals(expected = true, actual = state.showEmptyLibrary)
    assertEquals(expected = false, actual = state.showFreeBooksStart)
  }

  @Test
  fun `the buttons of the empty library open the free audio series and the screen that adds books`() =
    runTest {
      val navigator = mockk<Navigator>(relaxUnitFun = true)
      val freeBooks = freeBooks()
      val viewModel = viewModel(navigator = navigator, freeBooks = freeBooks)

      viewModel.onFindFreeBooksClick()
      viewModel.onChooseFolderClick()

      verifyOrder {
        freeBooks.open()
        navigator.goTo(Destination.AddContent(Origin.Default))
      }
    }

  @Test
  fun `after the remove, undo, the book is back`() = runTest {
    val freeBooks = freeBooks()
    val id = BookId("podcast://series/emma")

    viewModel(freeBooks = freeBooks).onUndoRemove(id)

    coVerify { freeBooks.restore(id) }
  }

  private fun weekListening(listenedThisWeek: Flow<Duration?> = flowOf(null)) =
    WeekListening(
      repo =
        mockk<ListeningStatsRepo> {
          every { listened(any(), any()) } returns listenedThisWeek
          every { serverListened(any(), any()) } returns flowOf(null)
        },
      clock =
        object : Clock {
          override fun now() = Instant.parse("2026-11-20T12:00:00Z")
        },
      zone = { ZoneOffset.UTC },
      firstDayOfWeek = { DayOfWeek.MONDAY },
    )

  private fun supportCard(
    eligible: Boolean = true,
    analytics: Analytics = mockk(relaxUnitFun = true),
  ): SupportCard {
    val now = Instant.parse("2026-11-20T12:00:00Z")
    return SupportCard(
      answeredStore = SupportCardAnsweredStore(Store(!eligible)),
      supporterStatusStore = SupporterStatusStore(Store(SupporterStatus())),
      statsRepo =
        mockk<ListeningStatsRepo> {
          coEvery { summary(any(), any()) } returns
            ListeningSummary(
              listened = 12.hours,
              listeningDays = 4,
              finishedBooks = listOf(FinishedBook(FINISHED_BOOK, now - 1.days)),
            )
        },
      clock =
        object : Clock {
          override fun now() = now
        },
      analytics = analytics,
    )
  }

  private fun survey(remoteUrl: String = ""): Survey {
    return Survey(
      surveyUrlFeatureFlag = SurveyUrlFeatureFlag(MemoryFeatureFlag(remoteUrl)),
      handledSurveysStore = HandledSurveysStore(Store(emptyMap())),
      localSurvey =
        mockk {
          coEvery { url() } returns null
        },
      clock =
        object : Clock {
          override fun now(): Instant = Instant.parse("2026-10-20T10:00:00Z")
        },
      zone = { ZoneOffset.UTC },
      appInfoProvider =
        mockk {
          every { versionName } returns "1.2.3"
          every { installer } returns "org.fdroid.fdroid"
          every { installTime } returns Instant.parse("2026-10-06T10:00:00Z")
        },
      analytics = mockk(relaxUnitFun = true),
    )
  }

  private companion object {
    const val SURVEY_URL = "https://survey.example/s"
    val FINISHED_BOOK = BookId("finished")
  }
}
