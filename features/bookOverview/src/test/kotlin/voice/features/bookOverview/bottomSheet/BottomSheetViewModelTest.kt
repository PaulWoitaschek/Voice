package voice.features.bookOverview.bottomSheet

import android.net.Uri
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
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
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.audiobookshelf.download.DownloadStorage
import voice.core.audiobookshelf.download.DownloadStorageState
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.audioSeriesId
import voice.core.data.repo.BookRepository
import voice.core.freebooks.RssLibrary
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlayerController
import voice.core.scanner.FoundBookLocation
import voice.core.scanner.FoundBookLocator
import voice.features.bookOverview.book
import voice.features.bookOverview.chapter
import voice.features.bookOverview.launchStartedMolecule
import voice.features.bookOverview.select.BookSelectionRequests
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@OptIn(ExperimentalCoroutinesApi::class)
class BottomSheetViewModelTest {

  private val dispatcher = StandardTestDispatcher()

  private val book =
    book(chapters = listOf(chapter(duration = 10_000), chapter(duration = 10_000)), time = 0)
  private val storedBook = MutableStateFlow<Book?>(book)
  private val serverBook = book(time = 0, id = BookId("abs://item/1"))
  private val freeBook = book(time = 0, id = BookId("podcast://series/emma"))
  private val season = book(time = 1_000, id = audioSeriesId("rss/berlin/2"))
  private val rssLibrary = mockk<RssLibrary>()
  private val downloadStates = MutableStateFlow<Map<BookId, BookDownloadState>>(emptyMap())
  private val storage =
    MutableStateFlow(DownloadStorageState(DownloadStorage.Phone, sdCardPresent = false))
  private val serverAccount =
    mockk<ServerAccount> {
      every { serverName } returns flowOf("audiobooks.example.com")
    }
  private val serverDownloads =
    mockk<ServerDownloads>(relaxUnitFun = true) {
      every { states } returns downloadStates
      every { storage } returns this@BottomSheetViewModelTest.storage
      coEvery { shouldAskForNotifications() } returns true
    }
  private val livePlaybackState = MutableStateFlow<LivePlaybackState?>(null)

  private val repo =
    mockk<BookRepository> {
      every { flow(book.id) } returns storedBook
      every { flow(serverBook.id) } returns MutableStateFlow(serverBook)
      every { flow(freeBook.id) } returns MutableStateFlow(freeBook)
      every { flow(season.id) } returns MutableStateFlow(season)
    }
  private val playerController =
    mockk<PlayerController> {
      every { livePlaybackStateFlow(any()) } returns livePlaybackState
    }
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val bookSelectionRequests = BookSelectionRequests()
  private val foundBookLocator =
    mockk<FoundBookLocator> {
      coEvery { locate(any()) } returns null
    }
  private val location = mockk<FoundBookLocation>()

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
          it.copy(
            currentChapter = book.chapters[1].id,
            positionInChapter = 0,
            status = BookCategory.CURRENT,
          )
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
  fun `an audio series offers the download that fits its state`() =
    runTest(dispatcher) {
      viewModel(bookId = freeBook.id).test {
        val state = awaitLoaded()
        assertEquals(listOf(BottomSheetItem.Edit, BottomSheetItem.Download), state.items)
        assertEquals(BookDownloadState.NotDownloaded, state.download)
        assertTrue(state.askForNotifications)

        downloadStates.value = mapOf(freeBook.id to BookDownloadState.Downloaded(bytes = 10))

        assertEquals(
          listOf(BottomSheetItem.Edit, BottomSheetItem.RemoveDownload),
          awaitItem()!!.items,
        )
      }
    }

  @Test
  fun `remove the download of season 2 and the book can still stream`() =
    runTest(dispatcher) {
      val model = bottomSheetViewModel(bookId = season.id)
      downloadStates.value = mapOf(season.id to BookDownloadState.Downloaded(bytes = 10))
      backgroundScope
        .launchStartedMolecule { model.state() }
        .test {
          val downloaded = awaitLoaded()
          assertEquals(BookSource.RssFeed(BookSource.Download.Done), downloaded.source)
          assertTrue(BottomSheetItem.RemoveDownload in downloaded.items)
          assertTrue(BottomSheetItem.RefreshFeed in downloaded.items)
          assertFalse(BottomSheetItem.ReplaceFeedLink in downloaded.items)

          model.onItemClick(BottomSheetItem.RemoveDownload)
          coVerify { serverDownloads.remove(season.id) }
          downloadStates.value = emptyMap()
          val streaming = awaitItem()!!
          assertEquals(BookSource.RssFeed(BookSource.Download.None), streaming.source)
          assertEquals(downloaded.book, streaming.book)
          assertTrue(BottomSheetItem.Download in streaming.items)
          coVerify(exactly = 0) {
            val _ = rssLibrary.refresh(any())
          }
        }
    }

  @Test
  fun `when the feed is unreachable the menu offers to replace its link`() =
    runTest(dispatcher) {
      val model = bottomSheetViewModel(bookId = season.id)
      coEvery { rssLibrary.refresh(season.id) } returns false
      backgroundScope
        .launchStartedMolecule { model.state() }
        .test {
          val before = awaitLoaded()
          model.onItemClick(BottomSheetItem.RefreshFeed)
          val after = awaitItem()!!
          assertEquals(FeedRefresh.Failed, after.feedRefresh)
          assertEquals(before.book, after.book)
          assertTrue(BottomSheetItem.ReplaceFeedLink in after.items)

          model.onItemClick(BottomSheetItem.ReplaceFeedLink)
          verify { navigator.goTo(Destination.AddRssFeed(Origin.Default, replace = season.id)) }
        }
    }

  @Test
  fun `refresh feed runs once for a second tap and shows success`() =
    runTest(dispatcher) {
      val model = bottomSheetViewModel(bookId = season.id)
      coEvery { rssLibrary.refresh(season.id) } coAnswers
        {
          delay(1_000)
          true
        }
      backgroundScope
        .launchStartedMolecule { model.state() }
        .test {
          assertEquals(FeedRefresh.Idle, awaitLoaded().feedRefresh)
          launch { model.onItemClick(BottomSheetItem.RefreshFeed) }
          assertEquals(FeedRefresh.Loading, awaitItem()!!.feedRefresh)
          model.onItemClick(BottomSheetItem.RefreshFeed)
          assertEquals(FeedRefresh.Success, awaitItem()!!.feedRefresh)
          coVerify(exactly = 1) {
            val _ = rssLibrary.refresh(season.id)
          }
        }
    }

  @Test
  fun `library, an audio series, open the book menu, free audio series`() =
    runTest(dispatcher) {
      viewModel(bookId = freeBook.id).test {
        assertEquals(BookSource.AudioSeries(BookSource.Download.None), awaitLoaded().source)

        downloadStates.value = mapOf(freeBook.id to BookDownloadState.Downloaded(bytes = 10))

        assertEquals(BookSource.AudioSeries(BookSource.Download.Done), awaitItem()!!.source)
      }
    }

  @Test
  fun `an audio series says where it comes from without a server`() =
    runTest(dispatcher) {
      every { serverAccount.serverName } returns flowOf(null)

      viewModel(bookId = freeBook.id).test {
        assertEquals(BookSource.AudioSeries(BookSource.Download.None), awaitLoaded().source)
      }
    }

  @Test
  fun `a failed personal feed download identifies a missing SD card`() =
    runTest(dispatcher) {
      storage.value = DownloadStorageState(DownloadStorage.SdCard, sdCardPresent = false)
      downloadStates.value = mapOf(season.id to BookDownloadState.Failed)
      viewModel(bookId = season.id).test { assertTrue(awaitLoaded().needsSdCard) }
    }

  @Test
  fun `with the SD card chosen and pulled a new download fails with insert the SD card`() =
    runTest(dispatcher) {
      storage.value = DownloadStorageState(DownloadStorage.SdCard, sdCardPresent = false)
      downloadStates.value = mapOf(serverBook.id to BookDownloadState.Failed)

      viewModel(bookId = serverBook.id).test {
        val state = awaitLoaded()
        assertEquals(BookDownloadState.Failed, state.download)
        assertTrue(state.needsSdCard)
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
  fun `in the library, the actions of Die drei, one book with 160 files, show split or join`() =
    runTest(dispatcher) {
      coEvery { foundBookLocator.locate(book.id) } returns location

      viewModel().test {
        assertTrue(BottomSheetItem.SplitOrJoin in awaitLoaded().items)
      }
    }

  @Test
  fun `a tap on split or join opens the preview of the added folder at the row of the book`() =
    runTest(dispatcher) {
      val folder = mockk<Uri>()
      val row = mockk<Uri>()
      coEvery { foundBookLocator.locate(book.id) } returns FoundBookLocation(folder, row)

      bottomSheetViewModel().onItemClick(BottomSheetItem.SplitOrJoin)

      verify {
        navigator.goTo(
          Destination.FindBooks(uri = folder, origin = Origin.Default, added = true, focus = row),
        )
      }
    }

  @Test
  fun `the actions of a file added on its own, a book from Audiobookshelf or from a folder with a layout have no split or join`() =
    runTest(dispatcher) {
      viewModel().test {
        assertFalse(BottomSheetItem.SplitOrJoin in awaitLoaded().items)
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
      foundBookLocator = foundBookLocator,
      rssLibrary = rssLibrary,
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
