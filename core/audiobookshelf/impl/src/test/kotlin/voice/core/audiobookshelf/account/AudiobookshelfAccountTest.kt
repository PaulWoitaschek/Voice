package voice.core.audiobookshelf.account

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.freeBook
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.serverBook
import voice.core.audiobookshelf.sync.AudiobookshelfSync
import voice.core.audiobookshelf.sync.ProgressSync
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.repo.BookContentRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.PlayerController

class AudiobookshelfAccountTest {

  private val serverBook = serverBook().content
  private val freeBook = freeBook().content

  private val accountStore =
    AccountStore(
      MemoryDataStore<Account?>(
        Account(
          serverUrl = "https://audiobooks.example.com/",
          userId = "user",
          username = "paul",
          accessToken = "access",
          refreshToken = "refresh",
          libraryIds = listOf("library"),
          serverVersion = "2.37.1",
        ),
      ),
    )
  private val downloads = mockk<AudiobookshelfDownloads>(relaxUnitFun = true)
  private val contentRepo =
    mockk<BookContentRepo>(relaxUnitFun = true) {
      coEvery { all() } returns listOf(serverBook, freeBook)
    }
  private val progressSync = mockk<ProgressSync>(relaxUnitFun = true)
  private val playerController = mockk<PlayerController>(relaxUnitFun = true)
  private val currentBookStore = CurrentBookStore(MemoryDataStore<BookId?>(null))

  private val account =
    AudiobookshelfAccount(
      accountStore = accountStore,
      http =
        mockk<AudiobookshelfHttp> {
          coEvery { api(any()).logout(any()) } throws IOException()
        },
      previews = mockk(),
      sync = mockk<AudiobookshelfSync>(relaxUnitFun = true),
      progressSync = progressSync,
      downloads = downloads,
      contentRepo = contentRepo,
      currentBookStore = currentBookStore,
      playerController = playerController,
      analytics = mockk(relaxUnitFun = true),
    )

  @Test
  fun `signing out takes the server books and keeps the free books`() = runTest {
    account.signOut()

    assertNull(accountStore.data.first())
    coVerify { contentRepo.put(serverBook.copy(isActive = false)) }
    coVerify(exactly = 0) { contentRepo.put(match<BookContent> { it.id == freeBook.id }) }
    coVerify { progressSync.forget(setOf(serverBook.id)) }
  }

  @Test
  fun `signing out takes the downloads of the server and keeps the ones of free books`() = runTest {
    account.signOut()

    coVerify { downloads.removeServerDownloads() }
    coVerify(exactly = 0) { downloads.removeAll() }
    coVerify(exactly = 0) { downloads.remove(any()) }
  }

  @Test
  fun `a free book keeps playing when signing out`() = runTest {
    currentBookStore.updateData { freeBook.id }

    account.signOut()

    assertEquals(freeBook.id, currentBookStore.data.first())
    verify(exactly = 0) { playerController.pause() }
  }

  @Test
  fun `a server book stops playing when signing out`() = runTest {
    currentBookStore.updateData { serverBook.id }

    account.signOut()

    assertNull(currentBookStore.data.first())
    verify { playerController.pause() }
  }
}
