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
import voice.core.audiobookshelf.MemoryStore
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.freeBook
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.serverBook
import voice.core.audiobookshelf.sync.AudiobookshelfSync
import voice.core.audiobookshelf.testAccount
import voice.core.data.BookId
import voice.core.data.store.CurrentBookStore
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlayerController

class AudiobookshelfAccountTest {

  private val serverBook = serverBook().content
  private val freeBook = freeBook().content

  private val accountStore = AccountStore(MemoryStore<Account?>(testAccount))
  private val downloads = mockk<AudiobookshelfDownloads>(relaxUnitFun = true)
  private val sync = mockk<AudiobookshelfSync>(relaxUnitFun = true)
  private val playerController =
    mockk<PlayerController>(relaxUnitFun = true) {
      coEvery { livePlaybackState() } returns null
    }
  private val currentBookStore =
    MemoryStore<BookId?>(null).let { CurrentBookStore(it.data, it::updateData) { true } }

  private val account =
    AudiobookshelfAccount(
      accountStore = accountStore,
      http =
        mockk<AudiobookshelfHttp> {
          coEvery { api(any()).logout(any()) } throws IOException()
        },
      previews = mockk(),
      sync = sync,
      downloads = downloads,
      currentBookStore = currentBookStore,
      playerController = playerController,
      analytics = mockk(relaxUnitFun = true),
    )

  @Test
  fun `signing out takes the server books and keeps the free books`() = runTest {
    account.signOut()

    assertNull(accountStore.data.first())
    coVerify { sync.hideOtherAccounts(null) }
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
    currentBookStore.selectPlaying(freeBook.id)

    account.signOut()

    assertEquals(freeBook.id, currentBookStore.data.first())
    verify(exactly = 0) { playerController.unload(any()) }
  }

  @Test
  fun `a server book stops playing when signing out`() = runTest {
    currentBookStore.selectPlaying(serverBook.id)

    account.signOut()

    verify { playerController.unload(serverBook.id) }
  }

  @Test
  fun `a loaded server book is unloaded even after the selection changes`() = runTest {
    currentBookStore.selectPlaying(freeBook.id)
    coEvery { playerController.livePlaybackState() } returns
      LivePlaybackState(
        serverBook.id,
        serverBook.currentChapter,
        1000,
        isPlaying = false,
        playbackSpeed = 1F,
      )

    account.signOut()

    verify { playerController.unload(serverBook.id) }
    assertEquals(freeBook.id, currentBookStore.data.first())
  }

  @Test
  fun `a delayed sign out cannot disconnect another login`() = runTest {
    val next = testAccount.copy(userId = "other")
    accountStore.updateData { next }

    account.signOut(testAccount)

    assertEquals(next, accountStore.data.first())
    coVerify(exactly = 0) { downloads.removeServerDownloads() }
  }
}
