package voice.core.foldersync

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.ReadingProgress
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.DocumentFileWithUri
import voice.core.data.folders.FolderType
import voice.core.data.repo.BookmarkRepo
import voice.core.data.store.CurrentBookStore
import voice.core.data.syncKey
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LoadedBookProgress
import voice.core.playback.LoadedProgressResult
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.RemotePosition
import voice.core.playback.RemoteProgressImpl
import voice.core.playback.playstate.PlayStateManager
import voice.core.scanner.MediaScanTrigger
import voice.core.store.Store

@RunWith(AndroidJUnit4::class)
class FolderSyncTest {

  private val scope = TestScope()
  private val playState =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val playStateManager = PlayStateManager(playState)
  private val coordinator = PlaybackCoordinator(playStateManager, mockk(relaxUnitFun = true))
  private val loadedProgress =
    mockk<LoadedBookProgress> {
      coEvery { applyIfLoaded(any()) } returns LoadedProgressResult.NotLoaded
    }
  private val currentBookStore = Store<BookId?>(null)
  private val scannerActive = MutableStateFlow(false)
  private val mediaScanTrigger =
    mockk<MediaScanTrigger> {
      every { scannerActive } returns this@FolderSyncTest.scannerActive
    }
  private val written = mutableListOf<SyncFile>()
  private val syncFiles =
    mockk<SyncFiles> {
      every { canWrite(any()) } returns true
      every { read(any()) } returns emptyMap()
      every { write(folder(), any(), capture(written)) } returns Unit
    }
  private val audiobookFolders =
    mockk<AudiobookFolders> {
      every { all() } returns
        flowOf(
          mapOf(
            FolderType.Root to listOf(DocumentFileWithUri(documentFile = mockk(), uri = folder())),
          ),
        )
    }

  @Test
  fun `marking a book current at zero reaches another device without a seek`() = scope.runTest {
    val book = book()
    val repo = MemoryBookRepository(book)
    val incoming = place(file = 0, position = 0, status = BookCategory.CURRENT)
    otherDevice(book, SyncedBook(place = incoming))
    val sync = folderSync(repo)

    sync.sync()
    ownFile(sync, parseSyncFile(written.single().encode())!!)
    sync.sync()

    val saved = repo.get(book.id)!!
    assertEquals(BookCategory.CURRENT, saved.content.status)
    assertEquals(0L, saved.position)
    assertEquals(incoming, written.single().books.getValue(book.key()).place)
  }

  @Test
  fun `a finish syncs the end once and a later seek or reset replaces it`() = scope.runTest {
    val book = book(position = 12_000, lastPlayedAt = 1000)
    val repo = MemoryBookRepository(book)
    val sync = folderSync(repo)
    val finished = place(file = 0, position = 12_000, status = BookCategory.FINISHED)
    otherDevice(book, SyncedBook(place = finished))
    sync.sync()
    assertEquals(BookCategory.FINISHED, repo.get(book.id)!!.content.status)
    assertEquals(120_000L, repo.get(book.id)!!.position)
    ownFile(sync, parseSyncFile(written.single().encode())!!)
    sync.sync()
    assertEquals(
      finished.copy(file = 1, position = 60_000),
      parseSyncFile(written.single().encode())!!.books.getValue(book.key()).place,
    )

    otherDevice(
      book,
      SyncedBook(place = finished.copy(playedAt = 3000, status = BookCategory.CURRENT)),
    )
    sync.sync()
    assertEquals(BookCategory.CURRENT, repo.get(book.id)!!.content.status)
    assertEquals(12_000L, repo.get(book.id)!!.position)

    otherDevice(
      book,
      SyncedBook(
        place = place(file = 0, position = 0, playedAt = 4000, status = BookCategory.NOT_STARTED),
      ),
    )
    sync.sync()
    assertEquals(BookCategory.NOT_STARTED, repo.get(book.id)!!.content.status)
    assertEquals(0L, repo.get(book.id)!!.position)
  }

  @Test
  fun `a newer place from an older app keeps the local speed`() = scope.runTest {
    val book = book(currentFile = 0, position = 5000, lastPlayedAt = 1000, playbackSpeed = 1.75F)
    val repo = MemoryBookRepository(book)
    every { syncFiles.read(folder()) } returns mapOf("sync-other.json" to book.legacyFile())

    folderSync(repo).sync()

    val content = repo.get(book.id)!!.content
    assertEquals(book.chapters[1].id, content.currentChapter)
    assertEquals(3000, content.positionInChapter)
    assertEquals(Instant.fromEpochMilliseconds(2000), content.lastPlayedAt)
    assertEquals(1.75F, content.playbackSpeed)
  }

  @Test
  fun `a book first played on another device gets the local default speed`() = scope.runTest {
    val book = book()
    val repo = MemoryBookRepository(book)
    every { syncFiles.read(folder()) } returns mapOf("sync-other.json" to book.legacyFile())

    folderSync(repo).sync()

    assertEquals(
      book(currentFile = 1, position = 3000, lastPlayedAt = 2000, playbackSpeed = 1.25F),
      repo.get(book.id),
    )
  }

  @Test
  fun `changing only the local speed leaves an older sync file untouched`() = scope.runTest {
    val book = book(currentFile = 1, position = 3000, lastPlayedAt = 2000, playbackSpeed = 1.5F)
    val repo = MemoryBookRepository(book)
    val sync = folderSync(repo)
    ownFile(sync, book.legacyFile())

    repo.updateBook(book.id) { it.copy(playbackSpeed = 1.75F) }
    sync.sync()

    assertEquals(emptyList(), written)
  }

  @Test
  fun `one write per folder includes every copy and keeps a local jump during sync`() =
    scope.runTest {
      val first = book(path = "First")
      val copy = book(path = "Copy")
      val second =
        book(
          path = "Second",
          fileSizes = listOf(30, 40),
          lastPlayedAt = 1000,
          playbackSpeed = 1.75F,
        )
      val repo = spyk(MemoryBookRepository(first, copy, second))
      val remote = SyncedBook(place = place())
      every { syncFiles.read(folder()) } returns
        mapOf("sync-other.json" to SyncFile(mapOf(first.key() to remote, second.key() to remote)))
      coEvery { loadedProgress.applyIfLoaded(match { it.book == second }) } coAnswers
        {
          repo.updateBook(first.id) {
            it.copy(
              positionInChapter = 25_000,
              lastPlayedAt = Instant.fromEpochMilliseconds(3000),
              status = BookCategory.CURRENT,
            )
          }
          LoadedProgressResult.NotLoaded
        }

      folderSync(repo).sync()

      val local = place(file = 0, position = 25_000, playedAt = 3000)
      assertEquals(local, repo.get(first.id)!!.place())
      assertEquals(remote.place, repo.get(copy.id)!!.place())
      assertEquals(remote.place, repo.get(second.id)!!.place())
      assertEquals(1.25F, repo.get(copy.id)!!.content.playbackSpeed)
      assertEquals(1.75F, repo.get(second.id)!!.content.playbackSpeed)
      assertEquals(local, written.single().books.getValue(first.key()).place)
      assertEquals(remote.place, written.single().books.getValue(second.key()).place)
      coVerify(exactly = 1) { repo.updateBooks(setOf(first.id, copy.id, second.id), any()) }
    }

  @Test
  fun `a newer timestamp near the same place keeps the saved place in the folder`() =
    scope.runTest {
      val book = book(currentFile = 1, position = 2500, lastPlayedAt = 1000)
      otherDevice(book, SyncedBook(place = place()))

      folderSync(MemoryBookRepository(book)).sync()

      assertEquals(book.place(), written.single().books.getValue(book.key()).place)
    }

  @Test
  fun `a new sync file sends only the position to the player`() = scope.runTest {
    val book = book(currentFile = 0, position = 5000, lastPlayedAt = 1000, playbackSpeed = 1.75F)
    val repo = MemoryBookRepository(book)
    otherDevice(book, SyncedBook(place = place()))

    folderSync(repo).sync()

    val content = repo.get(book.id)!!.content
    assertEquals(3000, content.positionInChapter)
    assertEquals(1.75F, content.playbackSpeed)
    coVerify(exactly = 1) {
      val _ =
        loadedProgress.applyIfLoaded(
          RemotePosition(
            book,
            ReadingProgress.InProgress(BookPosition(book.chapters[1].id, 3000)),
            Instant.fromEpochMilliseconds(2000),
          ),
        )
    }
  }

  @Test
  fun `a rejected jump keeps the local place and speed`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val repo = MemoryBookRepository(book)
    coEvery { loadedProgress.applyIfLoaded(any()) } returns LoadedProgressResult.Rejected
    otherDevice(book, SyncedBook(place = place()))

    folderSync(repo).sync()

    assertEquals(book, repo.get(book.id))
    assertEquals(
      place(file = 0, position = 0, playedAt = 1000, status = BookCategory.NOT_STARTED),
      written.single().books.getValue(book.key()).place,
    )
  }

  @Test
  fun `a jump while reading the folder keeps its place`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val moved = book.update { it.copy(positionInChapter = 25_000, status = BookCategory.CURRENT) }
    val repo = spyk(MemoryBookRepository(moved))
    coEvery { repo.all() } returns listOf(book)
    otherDevice(book, SyncedBook(place = place()))

    folderSync(repo).sync()

    assertEquals(moved, repo.get(book.id))
    assertEquals(moved.place(), written.single().books.getValue(book.key()).place)
    coVerify(exactly = 0) {
      val _ = loadedProgress.applyIfLoaded(any())
    }
  }

  @Test
  fun `removing the target file blocks the jump`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val changed = book(fileSizes = listOf(10), lastPlayedAt = 1000)
    val repo = spyk(MemoryBookRepository(changed))
    coEvery { repo.all() } returns listOf(book)
    otherDevice(book, SyncedBook(place = place()))

    val sync = folderSync(repo)
    ownFile(sync, SyncFile(mapOf(book.key() to SyncedBook(place = book.place()))))
    sync.sync()

    assertEquals(emptyList(), written)
    assertEquals(changed, repo.get(book.id))
    coVerify(exactly = 0) {
      val _ = loadedProgress.applyIfLoaded(any())
    }
  }

  @Test
  fun `removing the target file before saving keeps the local place`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val changed = book(fileSizes = listOf(10), lastPlayedAt = 1000)
    val repo = spyk(MemoryBookRepository(changed))
    coEvery { repo.all() } returns listOf(book)
    coEvery { repo.get(book.id) } returns book andThenAnswer { callOriginal() }
    otherDevice(book, SyncedBook(place = place()))

    val sync = folderSync(repo)
    ownFile(sync, SyncFile(mapOf(book.key() to SyncedBook(place = book.place()))))
    sync.sync()

    assertEquals(emptyList(), written)
    assertEquals(changed, repo.get(book.id))
  }

  @Test
  fun `play during sync keeps the local place and speed`() = scope.runTest {
    val stored = syncRemotePosition { book, _ ->
      playState.value = PlayStateManager.PlayState.Playing(book.id)
    }

    assertEquals(book(lastPlayedAt = 1000), stored)
  }

  @Test
  fun `starting another book during sync only moves the folder book`() = scope.runTest {
    val other = PlayStateManager.PlayState.Playing(BookId("other"))
    val stored = syncRemotePosition { _, _ ->
      playState.value = other
    }

    assertEquals(
      book(currentFile = 1, position = 3000, lastPlayedAt = 2000),
      stored,
    )
    assertEquals(other, playStateManager.playState)
  }

  @Test
  fun `a seek during sync keeps the local place and speed`() = scope.runTest {
    val stored = syncRemotePosition { book, repo ->
      repo.updateBook(book.id) {
        it.copy(positionInChapter = 25_000, status = BookCategory.CURRENT)
      }
    }

    assertEquals(book(position = 25_000, lastPlayedAt = 1000), stored)
  }

  @Test
  fun `a play at the same place during sync keeps the local place and speed`() = scope.runTest {
    val stored = syncRemotePosition { book, repo ->
      repo.updateBook(book.id) { it.copy(lastPlayedAt = Instant.fromEpochMilliseconds(3000)) }
    }

    assertEquals(book(lastPlayedAt = 3000), stored)
  }

  @Test
  fun `a speed change during sync keeps the new speed and takes the newer place`() = scope.runTest {
    val stored = syncRemotePosition { book, repo ->
      repo.updateBook(book.id) { it.copy(playbackSpeed = 1.75F) }
    }

    assertEquals(
      book(currentFile = 1, position = 3000, playbackSpeed = 1.75F, lastPlayedAt = 2000),
      stored,
    )
  }

  @Test
  fun `a speed change while reading the folder still takes the newer place`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val faster = book.update { it.copy(playbackSpeed = 1.75F) }
    val repo = spyk(MemoryBookRepository(faster))
    coEvery { repo.all() } returns listOf(book)
    every { syncFiles.read(folder()) } returns mapOf("sync-other.json" to book.legacyFile())

    folderSync(repo).sync()

    assertEquals(
      book(currentFile = 1, position = 3000, playbackSpeed = 1.75F, lastPlayedAt = 2000),
      repo.get(book.id),
    )
    assertEquals(place().copy(status = null), written.single().books.getValue(book.key()).place)
  }

  @Test
  fun `a local jump to the same place keeps the local speed`() = scope.runTest {
    val stored = syncRemotePosition { book, repo ->
      repo.updateBook(book.id) {
        it.copy(
          currentChapter = book.chapters[1].id,
          positionInChapter = 3000,
          status = BookCategory.CURRENT,
          lastPlayedAt = Instant.fromEpochMilliseconds(3000),
        )
      }
    }

    assertEquals(
      book(currentFile = 1, position = 3000, lastPlayedAt = 3000),
      stored,
    )
  }

  @Test
  fun `a finished book syncs the end even when the player stopped a millisecond early`() =
    scope.runTest {
      val book = book(lastPlayedAt = 1000)
      val repo = spyk(MemoryBookRepository(book))
      val playedAt = Instant.fromEpochMilliseconds(2000)
      otherDevice(
        book,
        SyncedBook(place = place(position = 60_000, status = BookCategory.FINISHED)),
      )
      coEvery {
        loadedProgress.applyIfLoaded(
          RemotePosition(book, ReadingProgress.Finished, playedAt),
        )
      } coAnswers
        {
          repo.updateBook(book.id) {
            it.copy(
              currentChapter = book.chapters[1].id,
              positionInChapter = 59_999,
              status = BookCategory.FINISHED,
              lastPlayedAt = playedAt,
            )
          }
          LoadedProgressResult.Saved
        }

      val sync = folderSync(repo)
      sync.sync()
      ownFile(sync, written.single())
      sync.sync()

      assertEquals(
        place(position = 60_000, playedAt = 2000, status = BookCategory.FINISHED),
        written.single().books.getValue(book.key()).place,
      )
      coVerify(exactly = 1) { repo.updateBook(any(), any()) }
      coVerify(exactly = 0) { repo.updateBooks(match { it.isNotEmpty() }, any()) }
      coVerify(exactly = 1) {
        val _ = loadedProgress.applyIfLoaded(any())
      }
    }

  private suspend fun TestScope.syncRemotePosition(
    duringSync: suspend (Book, MemoryBookRepository) -> Unit,
  ): Book {
    val book = book(lastPlayedAt = 1000)
    val repo = MemoryBookRepository(book)
    coEvery {
      loadedProgress.applyIfLoaded(
        RemotePosition(
          book,
          ReadingProgress.InProgress(BookPosition(book.chapters[1].id, 3000)),
          Instant.fromEpochMilliseconds(2000),
        ),
      )
    } coAnswers
      {
        duringSync(book, repo)
        LoadedProgressResult.NotLoaded
      }
    otherDevice(book, SyncedBook(place = place()))
    folderSync(repo).sync()
    return repo.get(book.id)!!
  }

  @Test
  fun `a playing book keeps its place in the sync file and takes the new name`() = scope.runTest {
    val book = book(position = 5000, lastPlayedAt = 1000)
    val repo = MemoryBookRepository(book)
    playState.value = PlayStateManager.PlayState.Playing(book.id)
    val name = SyncedText("New name", changedAt = 2000)
    otherDevice(book, SyncedBook(place = place(), name = name))

    folderSync(repo).sync()

    val saved = written.single().books.getValue(book.key())
    assertEquals(place(file = 0, position = 5000, playedAt = 1000), saved.place)
    assertEquals(name, saved.name)
    assertEquals(name.value, repo.get(book.id)!!.custom.name)
  }

  @Test
  fun `the book playing here stays where it is`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val repo = MemoryBookRepository(book)
    playState.value = PlayStateManager.PlayState.Playing(book.id)

    otherDevice(book, SyncedBook(place = place()))
    folderSync(repo).sync()

    assertEquals(book, repo.get(book.id))
    coVerify(exactly = 0) {
      val _ = loadedProgress.applyIfLoaded(any())
    }
  }

  @Test
  fun `the place played here is written into the folder`() = scope.runTest {
    val book = book(currentFile = 1, position = 3000, lastPlayedAt = 2000)

    folderSync(MemoryBookRepository(book)).start()
    testScheduler.advanceTimeBy(4.seconds)

    assertEquals(
      expected =
        listOf(
          SyncFile(
            mapOf(
              book.key() to SyncedBook(place = place(file = 1, position = 3000, playedAt = 2000)),
            ),
          ),
        ),
      actual = written,
    )
  }

  @Test
  fun `a sync request takes over a newer place`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val repo = MemoryBookRepository(book)
    otherDevice(book, SyncedBook(place = place(position = 3000, playedAt = 2000)))

    folderSync(repo).requestSync()
    testScheduler.runCurrent()

    assertEquals(3000, repo.get(book.id)!!.content.positionInChapter)
  }

  @Test
  fun `without a current book, the book played last on another device becomes the current one`() =
    scope.runTest {
      val older = book(path = "Older", fileSizes = listOf(10, 20))
      val newer = book(path = "Newer", fileSizes = listOf(30, 40))
      every { syncFiles.read(folder()) } returns
        mapOf(
          "sync-other.json" to
            SyncFile(
              mapOf(
                older.key() to SyncedBook(place = place(playedAt = 1000)),
                newer.key() to SyncedBook(place = place(playedAt = 2000)),
              ),
            ),
        )

      folderSync(MemoryBookRepository(older, newer)).sync()

      assertEquals(newer.id, currentBookStore.data.first())
    }

  @Test
  fun `the current book stays when another book was played on another device`() = scope.runTest {
    val current = book(path = "Current", fileSizes = listOf(10, 20), lastPlayedAt = 1000)
    val other = book(path = "Other", fileSizes = listOf(30, 40))
    currentBookStore.updateData { current.id }
    otherDevice(other, SyncedBook(place = place(playedAt = 2000)))

    folderSync(MemoryBookRepository(current, other)).sync()

    assertEquals(current.id, currentBookStore.data.first())
  }

  @Test
  fun `a stale list cannot select a book hidden during sync`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val repo = spyk(MemoryBookRepository(book))
    every { syncFiles.canWrite(any()) } returns false
    coEvery { repo.get(book.id) } returns book.copy(content = book.content.copy(isActive = false))

    folderSync(repo).sync()

    assertNull(currentBookStore.data.first())
  }

  @Test
  fun `no book becomes the current one while the library is scanned`() = scope.runTest {
    val book = book()
    otherDevice(book, SyncedBook(place = place(playedAt = 2000)))
    scannerActive.value = true

    folderSync(MemoryBookRepository(book)).sync()

    assertNull(currentBookStore.data.first())
  }

  @Test
  fun `no book becomes the current one when none was played`() = scope.runTest {
    folderSync(MemoryBookRepository(book())).sync()

    assertNull(currentBookStore.data.first())
  }

  @Test
  fun `a rename during sync keeps the local title and takes the remote author`() = scope.runTest {
    val book = book()
    val renamed = book(customName = "Mine")
    val repo = spyk(MemoryBookRepository(renamed))
    coEvery { repo.all() } returns listOf(book) andThenAnswer { callOriginal() }
    val author = SyncedText("Author", changedAt = 2000)
    otherDevice(book, SyncedBook(name = SyncedText("Other", changedAt = 1000), author = author))
    val sync = folderSync(repo)

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertEquals(renamed.custom.copy(author = "Author"), repo.get(book.id)!!.custom)
    assertEquals(
      SyncedBook(name = SyncedText("Mine", changedAt = NOW), author = author),
      written.single().books.getValue(book.key()),
    )
  }

  @Test
  fun `a name from another device is taken, and not sent back`() = scope.runTest {
    val book = book()
    val repo = MemoryBookRepository(book)
    val name = SyncedText("Other", changedAt = 1000)
    otherDevice(book, SyncedBook(name = name))
    val folderSync = folderSync(repo)

    folderSync.sync()
    ownFile(folderSync, written.single())
    folderSync.sync()

    assertEquals("Other", repo.get(book.id)!!.custom.name)
    assertEquals(listOf(SyncFile(mapOf(book.key() to SyncedBook(name = name)))), written)
  }

  @Test
  fun `a name from another device that is the files' name here is not written`() = scope.runTest {
    val book = book(path = "Book")
    val repo = MemoryBookRepository(book)
    otherDevice(book, SyncedBook(name = SyncedText("Book", changedAt = 1000)))

    folderSync(repo).sync()

    assertNull(repo.get(book.id)!!.custom.name)
    assertEquals(emptyList(), written)
  }

  @Test
  fun `a custom name that is the files' name is not written`() = scope.runTest {
    val book =
      book(
        path = "Book",
        customName = "Book",
        currentFile = 1,
        position = 3000,
        lastPlayedAt = 2000,
      )

    folderSync(MemoryBookRepository(book)).sync()

    assertEquals(listOf(SyncFile(mapOf(book.key() to SyncedBook(place = place())))), written)
  }

  @Test
  fun `a name written before that is the files' name goes away`() = scope.runTest {
    val book = book(path = "Book")
    val folderSync = folderSync(MemoryBookRepository(book))
    ownFile(
      folderSync,
      SyncFile(mapOf(book.key() to SyncedBook(name = SyncedText("Book", changedAt = 0)))),
    )

    folderSync.sync()

    assertEquals(listOf(SyncFile(emptyMap())), written)
  }

  @Test
  fun `a name given here wins over an older one from another device`() = scope.runTest {
    val book = book(customName = "Mine")
    val repo = MemoryBookRepository(book)
    val folderSync = folderSync(repo)
    every { syncFiles.read(folder()) } returns
      mapOf(
        folderSync.ownFileName to
          SyncFile(mapOf(book.key() to SyncedBook(name = SyncedText("Earlier", changedAt = 1000)))),
        "sync-other.json" to
          SyncFile(mapOf(book.key() to SyncedBook(name = SyncedText("Other", changedAt = 2000)))),
      )

    folderSync.sync()

    assertEquals("Mine", repo.get(book.id)!!.custom.name)
    assertEquals(SyncedText("Mine", changedAt = NOW), written.single().books[book.key()]!!.name)
  }

  @Test
  fun `an author from another device is taken, and not sent back`() = scope.runTest {
    val book = book(author = "Files")
    val repo = MemoryBookRepository(book)
    val author = SyncedText("Other", changedAt = 1000)
    otherDevice(book, SyncedBook(author = author))
    val folderSync = folderSync(repo)

    folderSync.sync()
    ownFile(folderSync, written.single())
    folderSync.sync()

    assertEquals("Other", repo.get(book.id)!!.custom.author)
    assertEquals(listOf(SyncFile(mapOf(book.key() to SyncedBook(author = author)))), written)
  }

  @Test
  fun `a series and part from another device are taken, and not sent back`() = scope.runTest {
    val book = book(series = "Files", part = "1")
    val repo = MemoryBookRepository(book)
    val series = SyncedText("Other", changedAt = 1000)
    val part = SyncedText("2", changedAt = 1000)
    otherDevice(book, SyncedBook(series = series, part = part))
    val folderSync = folderSync(repo)

    folderSync.sync()
    ownFile(folderSync, written.single())
    folderSync.sync()

    assertEquals("Other", repo.get(book.id)!!.custom.series)
    assertEquals("2", repo.get(book.id)!!.custom.part)
    assertEquals(
      listOf(SyncFile(mapOf(book.key() to SyncedBook(series = series, part = part)))),
      written,
    )
  }

  @Test
  fun `a book hidden on another device is hidden here, and not sent back`() = scope.runTest {
    val book = book()
    val repo = MemoryBookRepository(book)
    val hidden = SyncedFlag(true, changedAt = 1000)
    otherDevice(book, SyncedBook(hidden = hidden))
    val folderSync = folderSync(repo)

    folderSync.sync()
    ownFile(folderSync, written.single())
    folderSync.sync()

    assertTrue(repo.get(book.id)!!.custom.hidden)
    assertEquals(listOf(SyncFile(mapOf(book.key() to SyncedBook(hidden = hidden)))), written)
  }

  @Test
  fun `a book shown again on another device is shown here`() = scope.runTest {
    val book = book(hidden = true)
    val repo = MemoryBookRepository(book)
    val folderSync = folderSync(repo)
    every { syncFiles.read(folder()) } returns
      mapOf(
        folderSync.ownFileName to
          SyncFile(mapOf(book.key() to SyncedBook(hidden = SyncedFlag(true, changedAt = 1000)))),
        "sync-other.json" to
          SyncFile(mapOf(book.key() to SyncedBook(hidden = SyncedFlag(false, changedAt = 2000)))),
      )

    folderSync.sync()

    assertFalse(repo.get(book.id)!!.custom.hidden)
  }

  @Test
  fun `putting the author back to the files' one is written, also when the files have none`() =
    scope.runTest {
      val book = book()
      val folderSync = folderSync(MemoryBookRepository(book))
      ownFile(
        folderSync,
        SyncFile(mapOf(book.key() to SyncedBook(author = SyncedText("Mine", changedAt = 1000)))),
      )

      folderSync.sync()

      assertEquals(
        listOf(
          SyncFile(
            mapOf(book.key() to SyncedBook(author = SyncedText(value = null, changedAt = NOW))),
          ),
        ),
        written,
      )
    }

  @Test
  fun `nothing is written when nothing changed`() = scope.runTest {
    val book = book(lastPlayedAt = 2000)
    val folderSync = folderSync(MemoryBookRepository(book))
    ownFile(
      folderSync,
      SyncFile(
        mapOf(
          book.key() to
            SyncedBook(
              place =
                place(file = 0, position = 0, playedAt = 2000, status = BookCategory.NOT_STARTED),
            ),
        ),
      ),
    )

    folderSync.sync()

    assertEquals(emptyList(), written)
  }

  @Test
  fun `a folder that can't be read is left alone`() = scope.runTest {
    val book = book(lastPlayedAt = 2000)
    every { syncFiles.read(folder()) } returns null

    folderSync(MemoryBookRepository(book)).sync()

    assertEquals(emptyList(), written)
  }

  @Test
  fun `a folder Voice can only read is left alone`() = scope.runTest {
    val book = book(lastPlayedAt = 1000)
    val repo = MemoryBookRepository(book)
    otherDevice(book, SyncedBook(place = place(position = 3000, playedAt = 2000)))
    every { syncFiles.canWrite(folder()) } returns false

    folderSync(repo).sync()

    assertEquals(book, repo.get(book.id))
    assertEquals(emptyList(), written)
  }

  @Test
  fun `a book that is missing keeps its entry`() = scope.runTest {
    val book = book(lastPlayedAt = 2000)
    val folderSync = folderSync(MemoryBookRepository(book))
    val missing = SyncedBook(name = SyncedText("Missing", changedAt = 1000))
    ownFile(folderSync, SyncFile(mapOf("missing" to missing)))

    folderSync.sync()

    assertEquals(missing, written.single().books["missing"])
  }

  @Test
  fun `a missing copy keeps its bookmark until the listener deletes it after the copy returns`() =
    scope.runTest {
      val first = book(path = "First")
      val second = book(path = "Second")
      val note = first.bookmark()
      val notes = MemoryBookmarkRepo(note)
      val sync = folderSync(MemoryBookRepository(second), notes)
      val known = SyncedBook(bookmarks = mapOf(note.id.value to note.synced(changedAt = 1000)))
      ownFile(sync, SyncFile(mapOf(first.key() to known)))

      sync.sync()
      sync.sync()

      assertTrue(written.isEmpty())
      val returned = folderSync(MemoryBookRepository(first, second), notes)
      notes.deleteBookmark(note.id)
      returned.sync()
      ownFile(returned, written.single())
      returned.sync()

      assertEquals(
        SyncedBook(deletedBookmarks = mapOf(note.id.value to NOW)),
        written.single().books.getValue(first.key()),
      )
    }

  @Test
  fun `a bookmark moved to another book during sync does not become a deletion`() = scope.runTest {
    val first = book(path = "First")
    val note = first.bookmark()
    val moved = book(path = "Second", fileSizes = listOf(30, 40)).bookmark(id = note.id.value)
    val notes = spyk(MemoryBookmarkRepo(moved))
    every { notes.flow() } returns flowOf(listOf(note)) andThenAnswer { callOriginal() }
    val sync = folderSync(MemoryBookRepository(first), notes)
    val known = SyncedBook(bookmarks = mapOf(note.id.value to note.synced()))
    val renamed = note.copy(title = "Other").synced(changedAt = 2000)
    val title = SyncedText("New title", changedAt = 2000)
    otherDevice(first, SyncedBook(name = title, bookmarks = mapOf(note.id.value to renamed)))
    ownFile(sync, SyncFile(mapOf(first.key() to known)))

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertEquals(listOf(moved), notes.bookmarks.value)
    assertEquals(known.copy(name = title), written.single().books.getValue(first.key()))
  }

  @Test
  fun `a bookmark from another device goes into the copy played last, and is not sent back`() =
    scope.runTest {
      val older = book(path = "Book", lastPlayedAt = 1000)
      val newer = book(path = "Copy of Book", lastPlayedAt = 2000)
      val bookmark = newer.bookmark(file = 1, time = 1000, addedAt = 100)
      val bookmarkRepo = spyk(MemoryBookmarkRepo())
      otherDevice(
        newer,
        SyncedBook(bookmarks = mapOf(bookmark.id.value to bookmark.synced(changedAt = 1500))),
      )
      val folderSync = folderSync(MemoryBookRepository(older, newer), bookmarkRepo)

      folderSync.sync()
      ownFile(folderSync, written.single())
      folderSync.sync()

      assertEquals(listOf(bookmark), bookmarkRepo.bookmarks.value)
      coVerify(exactly = 1) {
        val _ = bookmarkRepo.replaceBookmark(null, bookmark)
      }
      assertEquals(
        bookmark.synced(changedAt = 1500),
        written.single().books[newer.key()]!!.bookmarks[bookmark.id.value],
      )
    }

  @Test
  fun `a bookmark shared by two editions never turns into a deletion`() = scope.runTest {
    val first = book(path = "First")
    val second = book(path = "Second", fileSizes = listOf(30, 40))
    val bookmark = first.bookmark()
    val remote = SyncedBook(bookmarks = mapOf(bookmark.id.value to bookmark.synced()))
    every { syncFiles.read(folder()) } returns
      mapOf("sync-other.json" to SyncFile(mapOf(first.key() to remote, second.key() to remote)))
    val repo = MemoryBookmarkRepo()
    val sync = folderSync(MemoryBookRepository(first, second), repo)

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertEquals(1, repo.bookmarks.value.size)
    assertTrue(written.single().books.values.all { it.deletedBookmarks.isEmpty() })
  }

  @Test
  fun `a newer edit restores a deleted note in the same edition`() = scope.runTest {
    val book = book()
    val note = book.bookmark(title = "Revised")
    val notes = MemoryBookmarkRepo()
    val sync = folderSync(MemoryBookRepository(book), notes)
    val deleted = SyncedBook(deletedBookmarks = mapOf(note.id.value to 1000))
    val edited = SyncedBook(bookmarks = mapOf(note.id.value to note.synced(changedAt = 2000)))
    otherDevice(book, edited)
    ownFile(sync, SyncFile(mapOf(book.key() to deleted)))

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertEquals(listOf(note), notes.bookmarks.value)
    assertEquals(edited, written.single().books.getValue(book.key()))
  }

  @Test
  fun `a newer local deletion also wins over an edit in a previously deleted edition`() =
    scope.runTest {
      val first = book(path = "First")
      val second = book(path = "Second", fileSizes = listOf(30, 40))
      val note = second.bookmark()
      val deleted = SyncedBook(deletedBookmarks = mapOf(note.id.value to 1000))
      val known = SyncedBook(bookmarks = mapOf(note.id.value to note.synced()))
      val notes = MemoryBookmarkRepo()
      val sync = folderSync(MemoryBookRepository(first, second), notes)
      otherDevice(
        first,
        SyncedBook(bookmarks = mapOf(note.id.value to note.synced(changedAt = 2000))),
      )
      ownFile(sync, SyncFile(mapOf(first.key() to deleted, second.key() to known)))

      sync.sync()
      ownFile(sync, written.single())
      sync.sync()

      assertTrue(notes.bookmarks.value.isEmpty())
      assertEquals(
        NOW,
        written.single().books.getValue(second.key()).deletedBookmarks[note.id.value],
      )
    }

  @Test
  fun `another edition cannot bring back a deleted bookmark on the next sync`() = scope.runTest {
    val first = book(path = "First")
    val second = book(path = "Second", fileSizes = listOf(30, 40))
    val note = first.bookmark()
    val remote = SyncedBook(bookmarks = mapOf(note.id.value to note.synced()))
    every { syncFiles.read(folder()) } returns
      mapOf("sync-other.json" to SyncFile(mapOf(first.key() to remote, second.key() to remote)))
    val notes = MemoryBookmarkRepo(note)
    val sync = folderSync(MemoryBookRepository(second, first), notes)
    ownFile(sync, SyncFile(mapOf(first.key() to remote)))
    notes.deleteBookmark(note.id)

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertTrue(notes.bookmarks.value.isEmpty())
    val deleted = SyncedBook(deletedBookmarks = mapOf(note.id.value to NOW))
    assertEquals(mapOf(first.key() to deleted), written.single().books)
  }

  @Test
  fun `a bookmark in another edition leaves an earlier deletion in place`() = scope.runTest {
    val first = book(path = "First")
    val second = book(path = "Second", fileSizes = listOf(30, 40))
    val note = second.bookmark()
    val deleted = SyncedBook(deletedBookmarks = mapOf(note.id.value to 1000))
    val known = SyncedBook(bookmarks = mapOf(note.id.value to note.synced()))
    val sync = folderSync(MemoryBookRepository(first, second), MemoryBookmarkRepo(note))
    ownFile(sync, SyncFile(mapOf(first.key() to deleted, second.key() to known)))

    sync.sync()
    sync.sync()

    assertTrue(written.isEmpty())
  }

  @Test
  fun `a local bookmark in another edition keeps its ID`() = scope.runTest {
    val first = book(path = "First")
    val second = book(path = "Second", fileSizes = listOf(30, 40))
    val bookmark = first.bookmark()
    val repo = MemoryBookmarkRepo(bookmark)
    otherDevice(second, SyncedBook(bookmarks = mapOf(bookmark.id.value to bookmark.synced())))

    folderSync(MemoryBookRepository(first, second), repo).sync()

    assertEquals(listOf(bookmark), repo.bookmarks.value)
    assertEquals(setOf(first.key()), written.single().books.keys)
  }

  @Test
  fun `a shared position keeps the custom title of the last played copy`() = scope.runTest {
    val first = book(path = "First")
    val second = book(path = "Second", lastPlayedAt = 1000, customName = "Mine")
    otherDevice(first, SyncedBook(place = place()))
    val sync = folderSync(MemoryBookRepository(first, second))

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertEquals("Mine", written.single().books.getValue(first.key()).name?.value)
  }

  @Test
  fun `a local title change wins when a second copy still has the previous title`() =
    scope.runTest {
      val first = book(path = "First", lastPlayedAt = 1000, customName = "Mine")
      val second = book(path = "Second", lastPlayedAt = 1000, customName = "Old")
      val repo = MemoryBookRepository(first, second)
      val sync = folderSync(repo)
      otherDevice(first, SyncedBook(name = SyncedText("Other", changedAt = 2000)))
      val old = SyncedBook(name = SyncedText("Old", changedAt = 1000))
      ownFile(sync, SyncFile(mapOf(first.key() to old)))

      sync.sync()
      ownFile(sync, written.single())
      sync.sync()

      assertEquals("Mine", repo.get(first.id)!!.custom.name)
      assertEquals("Mine", written.single().books.getValue(first.key()).name?.value)
    }

  @Test
  fun `a different title on a second copy survives a remote rename`() = scope.runTest {
    val first = book(path = "First", lastPlayedAt = 1000, customName = "Old")
    val second = book(path = "Second", lastPlayedAt = 1000, customName = "Mine")
    val repo = MemoryBookRepository(first, second)
    val sync = folderSync(repo)
    otherDevice(first, SyncedBook(name = SyncedText("Other", changedAt = 2000)))
    val old = SyncedBook(name = SyncedText("Old", changedAt = 1000))
    ownFile(sync, SyncFile(mapOf(first.key() to old)))

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertEquals("Other", repo.get(first.id)!!.custom.name)
    assertEquals("Mine", repo.get(second.id)!!.custom.name)
  }

  @Test
  fun `a bookmark beyond the end keeps the remote time of the edit`() = scope.runTest {
    val book = book()
    val note = book.bookmark(time = 61_000)
    otherDevice(book, SyncedBook(bookmarks = mapOf(note.id.value to note.synced(changedAt = 1500))))
    val sync = folderSync(MemoryBookRepository(book))

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    val saved = written.single().books.getValue(book.key()).bookmarks.getValue(note.id.value)
    assertEquals(60_000, saved.time)
    assertEquals(1500, saved.changedAt)
  }

  @Test
  fun `a bookmark for a missing chapter does not become a deletion`() = scope.runTest {
    val book = book()
    val bookmark = book.bookmark()
    otherDevice(book, SyncedBook(bookmarks = mapOf(bookmark.id.value to bookmark.synced(file = 2))))

    folderSync(MemoryBookRepository(book)).sync()

    assertEquals(emptyList(), written)
  }

  @Test
  fun `a bookmark edited during sync survives a remote deletion`() = scope.runTest {
    val book = book()
    val bookmark = book.bookmark()
    val edited = bookmark.copy(title = "Mine")
    val repo = spyk(MemoryBookmarkRepo(edited))
    every { repo.flow() } returns flowOf(listOf(bookmark)) andThenAnswer { callOriginal() }
    otherDevice(book, SyncedBook(deletedBookmarks = mapOf(bookmark.id.value to 2000)))
    val sync = folderSync(MemoryBookRepository(book), repo)

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertEquals(listOf(edited), repo.bookmarks.value)
    assertEquals(
      SyncedBook(bookmarks = mapOf(bookmark.id.value to edited.synced(changedAt = NOW))),
      written.single().books.getValue(book.key()),
    )
  }

  @Test
  fun `a bookmark deleted during sync stays deleted after a remote edit`() = scope.runTest {
    val book = book()
    val bookmark = book.bookmark()
    val repo = spyk(MemoryBookmarkRepo())
    every { repo.flow() } returns flowOf(listOf(bookmark)) andThenAnswer { callOriginal() }
    val edited = bookmark.copy(title = "Other").synced(changedAt = 2000)
    otherDevice(book, SyncedBook(bookmarks = mapOf(bookmark.id.value to edited)))
    val sync = folderSync(MemoryBookRepository(book), repo)

    sync.sync()
    ownFile(sync, written.single())
    sync.sync()

    assertEquals(emptyList(), repo.bookmarks.value)
    assertEquals(
      SyncedBook(deletedBookmarks = mapOf(bookmark.id.value to NOW)),
      written.single().books.getValue(book.key()),
    )
  }

  @Test
  fun `a bookmark deleted on another device is deleted here`() = scope.runTest {
    val book = book()
    val bookmark = book.bookmark(addedAt = 100)
    val bookmarkRepo = MemoryBookmarkRepo(bookmark)
    otherDevice(book, SyncedBook(deletedBookmarks = mapOf(bookmark.id.value to 2000)))

    folderSync(MemoryBookRepository(book), bookmarkRepo).sync()

    assertEquals(emptyList(), bookmarkRepo.bookmarks.value)
    assertEquals(
      expected =
        SyncFile(
          mapOf(book.key() to SyncedBook(deletedBookmarks = mapOf(bookmark.id.value to 2000))),
        ),
      actual = written.single(),
    )
  }

  private fun otherDevice(
    book: Book,
    synced: SyncedBook,
  ) {
    every { syncFiles.read(folder()) } returns
      mapOf("sync-other.json" to SyncFile(mapOf(book.key() to synced)))
  }

  private fun ownFile(
    folderSync: FolderSync,
    file: SyncFile,
  ) {
    val files = syncFiles.read(folder()).orEmpty()
    every { syncFiles.read(folder()) } returns files + (folderSync.ownFileName to file)
  }

  private fun Book.key(): String = chapters.syncKey()!!

  private fun Book.legacyFile(): SyncFile =
    parseSyncFile(
      """{"books":{"${key()}":{"place":{"file":1,"position":3000,"speed":1.5,"playedAt":2000}}}}""",
    )!!

  private fun TestScope.folderSync(
    repo: MemoryBookRepository,
    bookmarkRepo: BookmarkRepo = MemoryBookmarkRepo(),
  ): FolderSync {
    val dispatcher = StandardTestDispatcher(testScheduler)
    return FolderSync(
      context = ApplicationProvider.getApplicationContext(),
      syncFiles = syncFiles,
      audiobookFolders = audiobookFolders,
      bookRepository = repo,
      bookmarkRepo = bookmarkRepo,
      remoteProgress =
        RemoteProgressImpl(
          repo,
          coordinator,
          loadedProgress,
          LastPlaybackSpeedStore(Store(1.25F)),
          mockk(relaxUnitFun = true),
        ),
      mediaScanTrigger = mediaScanTrigger,
      currentBookStore =
        CurrentBookStore(currentBookStore) { repo.get(it)?.content?.isActive == true },
      clock =
        object : Clock {
          override fun now(): Instant = Instant.fromEpochMilliseconds(NOW)
        },
      dispatcherProvider =
        DispatcherProvider(main = dispatcher, io = dispatcher, mainImmediate = dispatcher),
    )
  }
}

private const val NOW = 5000L
