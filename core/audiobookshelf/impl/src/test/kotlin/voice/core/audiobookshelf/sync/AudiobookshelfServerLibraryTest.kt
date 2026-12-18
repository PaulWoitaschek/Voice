package voice.core.audiobookshelf.sync

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.MemoryBookRepository
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.audiobookshelf.freeBook
import voice.core.audiobookshelf.serverBook
import voice.core.data.Book
import voice.core.data.BookId

class AudiobookshelfServerLibraryTest {

  private val freeBook = freeBook("emma")
  private val downloadedFreeBook = freeBook("persuasion")
  private val serverBook = serverBook("dune")
  private val downloadedServerBook = serverBook("emma")

  private val reachability = MutableStateFlow(ServerReachability.Reachable)
  private val online = MutableStateFlow(true)
  private val downloadStates =
    MutableStateFlow<Map<BookId, BookDownloadState>>(
      mapOf(
        downloadedFreeBook.id to BookDownloadState.Downloaded(bytes = 100),
        downloadedServerBook.id to BookDownloadState.Downloaded(bytes = 100),
        freeBook.id to
          BookDownloadState.Downloading(
            progress = 0.5F,
            downloadedBytes = 50,
            totalBytes = 100,
            waitingFor = null,
          ),
      ),
    )

  private val networkState =
    mockk<NetworkState> { every { online } returns this@AudiobookshelfServerLibraryTest.online }

  private val library = library(freeBook, downloadedFreeBook, serverBook, downloadedServerBook)

  private fun library(vararg books: Book) =
    AudiobookshelfServerLibrary(
      audiobookshelfSync =
        mockk {
          every { reachability } returns this@AudiobookshelfServerLibraryTest.reachability
          every { syncing } returns MutableStateFlow(false)
        },
      serverBookUpdate = mockk(),
      accountStore = AccountStore(MemoryDataStore(null)),
      downloads =
        mockk<AudiobookshelfDownloads> {
          every { states } returns downloadStates
        },
      bookRepository = MemoryBookRepository(*books),
      networkState = networkState,
    )

  @Test
  fun `with a network and a server that answers, each book is available`() = runTest {
    assertEquals(emptySet(), library.unavailableBooks.first())
  }

  @Test
  fun `without a network, a free book is only available with its whole download`() = runTest {
    online.value = false

    assertEquals(setOf(freeBook.id), library.unavailableBooks.first())
  }

  @Test
  fun `a free book is available when only the server doesn't answer`() = runTest {
    reachability.value = ServerReachability.Unreachable

    assertEquals(setOf(serverBook.id), library.unavailableBooks.first())
  }

  @Test
  fun `without a network and a server, only the downloaded books are available`() = runTest {
    online.value = false
    reachability.value = ServerReachability.Unreachable

    assertEquals(setOf(freeBook.id, serverBook.id), library.unavailableBooks.first())
  }

  @Test
  fun `a free book is available again once the network is back`() = runTest {
    online.value = false
    assertEquals(setOf(freeBook.id), library.unavailableBooks.first())

    online.value = true

    assertEquals(emptySet(), library.unavailableBooks.first())
  }

  @Test
  fun `a library without free books doesn't watch the network`() = runTest {
    online.value = false

    assertEquals(emptySet(), library(serverBook).unavailableBooks.first())
    verify(exactly = 0) {
      val _ = networkState.online
    }
  }
}
