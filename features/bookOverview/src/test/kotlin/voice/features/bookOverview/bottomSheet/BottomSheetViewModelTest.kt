package voice.features.bookOverview.bottomSheet

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.repo.BookRepository
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlayerController
import voice.core.scanner.BookSplitter
import voice.core.scanner.MediaScanTrigger
import voice.features.bookOverview.book
import voice.features.bookOverview.chapter
import voice.features.bookOverview.launchStartedMolecule
import voice.features.bookOverview.select.BookSelectionRequests
import voice.navigation.Destination
import voice.navigation.Navigator

@OptIn(ExperimentalCoroutinesApi::class)
class BottomSheetViewModelTest {

  private val dispatcher = StandardTestDispatcher()

  private val book =
    book(chapters = listOf(chapter(duration = 10_000), chapter(duration = 10_000)), time = 0)
  private val storedBook = MutableStateFlow<Book?>(book)
  private val serverBook = book(time = 0, id = BookId("abs://item/1"))
  private val downloadStates = MutableStateFlow<Map<BookId, BookDownloadState>>(emptyMap())
  private val serverAccount =
    mockk<ServerAccount> {
      every { serverName } returns flowOf("audiobooks.example.com")
    }
  private val serverDownloads =
    mockk<ServerDownloads>(relaxUnitFun = true) {
      every { states } returns downloadStates
      coEvery { shouldAskForNotifications() } returns true
    }
  private val livePlaybackState = MutableStateFlow<LivePlaybackState?>(null)

  private val repo =
    mockk<BookRepository> {
      every { flow(book.id) } returns storedBook
      every { flow(serverBook.id) } returns MutableStateFlow(serverBook)
    }
  private val playerController =
    mockk<PlayerController> {
      every { livePlaybackStateFlow(any()) } returns livePlaybackState
    }
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val bookSelectionRequests = BookSelectionRequests()
  private val bookSplitter =
    mockk<BookSplitter>(relaxUnitFun = true) {
      coEvery { splitCount(any()) } returns null
    }
  private val mediaScanTrigger = mockk<MediaScanTrigger>(relaxUnitFun = true)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)

  private val itemViewModel =
    mockk<BottomSheetItemViewModel>(relaxUnitFun = true) {
      coEvery { items(any()) } returns listOf(BottomSheetItem.Edit)
    }

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @AfterTest
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `shows the book with its category and items`() =
    runTest(dispatcher) {
      viewModel().test {
        val state = awaitLoaded()
        assertEquals(book.name, state.book.name)
        assertEquals(BookCategory.NOT_STARTED, state.category)
        assertEquals(listOf(BottomSheetItem.Edit), state.items)
      }
    }

  @Test
  fun `follows the book while it plays`() =
    runTest(dispatcher) {
      viewModel().test {
        assertEquals(0F, awaitLoaded().book.progress)

        storedBook.value = book.update {
          it.copy(currentChapter = book.chapters[1].id, positionInChapter = 0)
        }

        val state = awaitItem()!!
        assertEquals(0.5F, state.book.progress)
        assertEquals(BookCategory.CURRENT, state.category)
      }
    }

  @Test
  fun `follows the live position`() =
    runTest(dispatcher) {
      viewModel().test {
        assertEquals(0F, awaitLoaded().book.progress)

        livePlaybackState.value =
          LivePlaybackState(
            bookId = book.id,
            chapterId = book.chapters[1].id,
            positionMs = 5_000,
            isPlaying = true,
            playbackSpeed = 1F,
          )

        assertEquals(0.75F, awaitItem()!!.book.progress)
      }
    }

  @Test
  fun `a book that is gone closes the menu`() =
    runTest(dispatcher) {
      storedBook.value = null

      val state = viewModel()
      runCurrent()

      assertNull(state.value)
      verify { navigator.remove(Destination.BookActions(book.id)) }
    }

  @Test
  fun `an item click returns once the item is handled`() =
    runTest(dispatcher) {
      var handledItem: BottomSheetItem? = null
      val slowItemViewModel =
        mockk<BottomSheetItemViewModel> {
          coEvery { items(any()) } returns listOf(BottomSheetItem.Edit)
          coEvery { onItemClick(any(), any()) } coAnswers
            {
              delay(1_000)
              handledItem = secondArg()
            }
        }

      bottomSheetViewModel(itemViewModels = setOf(slowItemViewModel))
        .onItemClick(BottomSheetItem.Edit)

      assertEquals(BottomSheetItem.Edit, handledItem)
    }

  @Test
  fun `a server book offers the download that fits its state while the sheet is open`() =
    runTest(dispatcher) {
      viewModel(bookId = serverBook.id).test {
        assertEquals(listOf(BottomSheetItem.Edit, BottomSheetItem.Download), awaitLoaded().items)

        val downloading =
          BookDownloadState.Downloading(
            progress = 0.5F,
            downloadedBytes = 5,
            totalBytes = 10,
            waitingFor = null,
          )
        downloadStates.value = mapOf(serverBook.id to downloading)
        val state = awaitItem()!!
        assertEquals(listOf(BottomSheetItem.Edit, BottomSheetItem.StopDownload), state.items)
        assertEquals(downloading, state.download)

        downloadStates.value = mapOf(serverBook.id to BookDownloadState.Failed)
        assertEquals(
          listOf(
            BottomSheetItem.Edit,
            BottomSheetItem.RetryDownload,
            BottomSheetItem.RemoveDownload,
          ),
          awaitItem()!!.items,
        )
      }
    }

  @Test
  fun `a book on the device shows where it comes from once a server is connected`() =
    runTest(dispatcher) {
      viewModel().test {
        val state = awaitLoaded()
        assertEquals(BookSource.Device, state.source)
        assertNull(state.download)
      }
    }

  @Test
  fun `stopping a download removes it`() =
    runTest(dispatcher) {
      val viewModel = bottomSheetViewModel(bookId = serverBook.id)

      viewModel.onItemClick(BottomSheetItem.Download)
      viewModel.onItemClick(BottomSheetItem.StopDownload)

      coVerify(exactly = 1) {
        serverDownloads.download(serverBook.id)
        serverDownloads.remove(serverBook.id)
      }
    }

  @Test
  fun `voice asks for notifications when the server library wants it`() =
    runTest(dispatcher) {
      viewModel(bookId = serverBook.id).test {
        assertTrue(awaitLoaded().askForNotifications)
      }
    }

  @Test
  fun `voice does not ask for notifications again once the server library has them`() =
    runTest(dispatcher) {
      coEvery { serverDownloads.shouldAskForNotifications() } returns false

      viewModel(bookId = serverBook.id).test {
        assertFalse(awaitLoaded().askForNotifications)
      }
    }

  @Test
  fun `asking for notifications is passed on to the server library`() =
    runTest(dispatcher) {
      bottomSheetViewModel(bookId = serverBook.id).onAskedForNotifications()
      runCurrent()

      coVerify { serverDownloads.onAskedForNotifications() }
    }

  @Test
  fun `select only shows while a screen under the sheet can select`() =
    runTest(dispatcher) {
      viewModel().test {
        assertFalse(BottomSheetItem.Select in awaitLoaded().items)

        backgroundScope.launch { bookSelectionRequests.requests.collect {} }

        assertEquals(listOf(BottomSheetItem.Edit, BottomSheetItem.Select), awaitItem()!!.items)
      }
    }

  @Test
  fun `select asks the screen to select the book`() =
    runTest(dispatcher) {
      val requests = mutableListOf<BookId>()
      backgroundScope.launch { bookSelectionRequests.requests.collect { requests += it } }
      runCurrent()

      bottomSheetViewModel().onItemClick(BottomSheetItem.Select)
      runCurrent()

      assertEquals(listOf(book.id), requests)
    }

  @Test
  fun `closing removes the menu of the book`() =
    runTest(dispatcher) {
      bottomSheetViewModel().onClose()

      verify { navigator.remove(Destination.BookActions(book.id)) }
    }

  @Test
  fun `the actions of a book with 160 files show split into 160 books`() =
    runTest(dispatcher) {
      coEvery { bookSplitter.splitCount(book.id) } returns 160

      viewModel().test {
        val state = awaitLoaded()
        assertEquals(EditBookBottomSheetState.Split(count = 160, asks = false), state.split)
        assertTrue(BottomSheetItem.Split in state.items)
      }
    }

  @Test
  fun `a tap on split into 160 books splits the book without asking`() =
    runTest(dispatcher) {
      coEvery { bookSplitter.splitCount(book.id) } returns 160
      val viewModel = bottomSheetViewModel()

      viewModel.onItemClick(BottomSheetItem.Split)

      coVerify { bookSplitter.split(book.id) }
      verify { analytics.event("books_split", mapOf("from" to "library")) }
      verify { mediaScanTrigger.scan(restartIfScanning = true) }
    }

  @Test
  fun `the actions of a book with a cover of its own ask before the split`() =
    runTest(dispatcher) {
      coEvery { bookSplitter.splitCount(book.id) } returns 12
      storedBook.value = book.copy(custom = book.custom.copy(cover = File("cover.jpg")))

      viewModel().test {
        assertEquals(EditBookBottomSheetState.Split(count = 12, asks = true), awaitLoaded().split)
      }
      coVerify(exactly = 0) { bookSplitter.split(any()) }
    }

  @Test
  fun `the actions of a book with a name of its own ask before the split`() =
    runTest(dispatcher) {
      coEvery { bookSplitter.splitCount(book.id) } returns 12
      storedBook.value = book.copy(custom = book.custom.copy(name = "My book"))

      viewModel().test {
        assertEquals(EditBookBottomSheetState.Split(count = 12, asks = true), awaitLoaded().split)
      }
    }

  @Test
  fun `the actions of a book that can't be split have no entry to split`() =
    runTest(dispatcher) {
      viewModel().test {
        val state = awaitLoaded()
        assertNull(state.split)
        assertFalse(BottomSheetItem.Split in state.items)
      }
    }

  private fun bottomSheetViewModel(
    itemViewModels: Set<BottomSheetItemViewModel> = setOf(itemViewModel),
    bookId: BookId = book.id,
  ) =
    BottomSheetViewModel(
      bookId = bookId,
      viewModels = itemViewModels,
      repo = repo,
      serverAccount = serverAccount,
      serverDownloads = serverDownloads,
      navigator = navigator,
      playerController = playerController,
      bookSelectionRequests = bookSelectionRequests,
      bookSplitter = bookSplitter,
      mediaScanTrigger = mediaScanTrigger,
      analytics = analytics,
    )

  private fun TestScope.viewModel(
    bookId: BookId = book.id,
  ): StateFlow<EditBookBottomSheetState?> {
    val viewModel =
      bottomSheetViewModel(
        bookId = bookId,
      )
    return backgroundScope.launchStartedMolecule {
      viewModel.state()
    }
  }

  private suspend fun ReceiveTurbine<EditBookBottomSheetState?>.awaitLoaded():
    EditBookBottomSheetState {
    while (true) {
      awaitItem()?.let {
        return it
      }
    }
  }
}
