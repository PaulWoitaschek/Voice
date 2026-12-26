package voice.features.audiobookshelf.settings

import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.AudiobookshelfConnection
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.ServerLibrary
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.download.BookDownload
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.audiobookshelf.download.DownloadStorage
import voice.core.audiobookshelf.download.DownloadStorageState
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.BookId

class DownloadStorageTest {

  private val scope = TestScope()
  private val storage =
    MutableStateFlow(DownloadStorageState(DownloadStorage.Phone, sdCardPresent = false))
  private val books = MutableStateFlow<List<BookDownload>>(emptyList())
  private val usedBytes = MutableStateFlow(0L)
  private val downloads =
    mockk<ServerDownloads>(relaxUnitFun = true) {
      every { storage } returns this@DownloadStorageTest.storage
      every { books } returns this@DownloadStorageTest.books
      every { usedBytes } returns this@DownloadStorageTest.usedBytes
      every { downloadOverMobileData } returns flowOf(false)
    }
  private val serverAccount =
    mockk<ServerAccount> {
      every { connection } returns
        flowOf(
          AudiobookshelfConnection(
            serverName = "server",
            username = "user",
            libraryIds = listOf("1"),
            needsLogin = false,
          ),
        )
      coEvery { libraries() } returns null
    }
  private val serverLibrary =
    mockk<ServerLibrary> {
      every { reachability } returns MutableStateFlow(ServerReachability.Reachable)
      every { syncing } returns MutableStateFlow(false)
    }
  private val viewModel =
    AudiobookshelfSettingsViewModel(
      serverAccount = serverAccount,
      serverLibrary = serverLibrary,
      downloads = downloads,
      navigator = mockk(),
      dispatcherProvider =
        DispatcherProvider(scope.coroutineContext, scope.coroutineContext, scope.coroutineContext),
    )

  @Test
  fun `the first visible download settings show the saved mobile data and storage choices`() =
    scope.runTest {
      val mobile = MutableStateFlow<Boolean?>(null)
      val location = MutableStateFlow<DownloadStorageState?>(null)
      every { downloads.downloadOverMobileData } returns mobile.filterNotNull()
      every { downloads.storage } returns location.filterNotNull()

      val states =
        backgroundScope.launchMolecule(RecompositionMode.Immediate) { viewModel.viewState() }
      runCurrent()
      assertNull(states.value)
      location.value = DownloadStorageState(DownloadStorage.SdCard, sdCardPresent = true)
      runCurrent()
      assertNull(states.value)
      mobile.value = true
      runCurrent()
      assertEquals(true, states.value?.downloadOverMobileData)
      assertEquals(location.value, states.value?.storage)
    }

  @Test
  fun `a phone without an SD card offers no choice`() = scope.runTest {
    assertNull(viewState().storage)
  }

  @Test
  fun `a phone with an SD card offers to save downloads to the phone`() = scope.runTest {
    storage.value = DownloadStorageState(DownloadStorage.Phone, sdCardPresent = true)

    assertEquals(
      DownloadStorageState(DownloadStorage.Phone, sdCardPresent = true),
      viewState().storage,
    )
  }

  @Test
  fun `choosing the SD card without downloads applies at once without asking`() = scope.runTest {
    storage.value = DownloadStorageState(DownloadStorage.Phone, sdCardPresent = true)

    viewModel.onStorageSelect(DownloadStorage.SdCard)
    runCurrent()

    coVerify { downloads.setStorage(DownloadStorage.SdCard) }
    assertNull(viewState().confirmStorage)
  }

  @Test
  fun `choosing the SD card with 3 downloaded books asks first and removes them after switch`() =
    scope.runTest {
      storage.value = DownloadStorageState(DownloadStorage.Phone, sdCardPresent = true)
      books.value = List(3) { download(it, BookDownloadState.Downloaded(bytes = 100)) }

      viewModel.onStorageSelect(DownloadStorage.SdCard)
      runCurrent()
      assertEquals(DownloadStorage.SdCard, viewState().confirmStorage)
      coVerify(exactly = 0) { downloads.setStorage(any()) }

      viewModel.onConfirmStorage()
      runCurrent()

      coVerify { downloads.setStorage(DownloadStorage.SdCard) }
      assertNull(viewState().confirmStorage)
    }

  @Test
  fun `choosing the SD card and then cancel keeps the phone and the 3 downloads`() = scope.runTest {
    storage.value = DownloadStorageState(DownloadStorage.Phone, sdCardPresent = true)
    books.value = List(3) { download(it, BookDownloadState.Downloaded(bytes = 100)) }

    viewModel.onStorageSelect(DownloadStorage.SdCard)
    runCurrent()
    viewModel.onDismissStorage()
    runCurrent()

    assertNull(viewState().confirmStorage)
    coVerify(exactly = 0) { downloads.setStorage(any()) }
  }

  @Test
  fun `with the SD card chosen and pulled the downloads show SD card not found and offer the phone`() =
    scope.runTest {
      storage.value = DownloadStorageState(DownloadStorage.SdCard, sdCardPresent = false)

      assertEquals(
        DownloadStorageState(DownloadStorage.SdCard, sdCardPresent = false),
        viewState().storage,
      )

      viewModel.onStorageSelect(DownloadStorage.Phone)
      runCurrent()
      assertEquals(DownloadStorage.Phone, viewState().confirmStorage)
      viewModel.onConfirmStorage()
      runCurrent()

      coVerify { downloads.setStorage(DownloadStorage.Phone) }
    }

  @Test
  fun `with the SD card chosen and pulled choosing the phone and then cancel keeps the SD card downloads`() =
    scope.runTest {
      storage.value = DownloadStorageState(DownloadStorage.SdCard, sdCardPresent = false)

      viewModel.onStorageSelect(DownloadStorage.Phone)
      runCurrent()
      viewModel.onDismissStorage()
      runCurrent()

      coVerify(exactly = 0) { downloads.setStorage(any()) }
    }

  private suspend fun viewState(): AudiobookshelfSettingsViewState {
    var state: AudiobookshelfSettingsViewState? = null
    scope.backgroundScope
      .launchMolecule(RecompositionMode.Immediate) { viewModel.viewState() }
      .filterNotNull()
      .test { state = awaitItem() }
    return state!!
  }

  private fun download(
    index: Int,
    state: BookDownloadState,
  ): BookDownload {
    val book = mockk<Book> { every { id } returns BookId("abs://item/$index") }
    every { book.name } returns "Book $index"
    every { book.coverUrl } returns null
    return BookDownload(book, state)
  }
}
