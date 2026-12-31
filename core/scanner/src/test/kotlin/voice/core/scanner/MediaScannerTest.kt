package voice.core.scanner

import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.mockk
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Bookmark
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.ListeningEvent
import voice.core.data.ListeningSession
import voice.core.data.ListeningTally
import voice.core.data.MAX_CHAPTER_IDS_BYTES
import voice.core.data.MarkData
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.data.isAudioFile
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookContentRepoImpl
import voice.core.data.repo.BookRepositoryImpl
import voice.core.data.repo.ChapterRepoImpl
import voice.core.data.repo.CustomMetadataRepoImpl
import voice.core.data.repo.ScannedBookRepo
import voice.core.data.repo.ScannedBookRepoImpl
import voice.core.data.repo.internals.AppDb
import voice.core.data.store.CurrentBookStore
import voice.core.data.toUri
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.FileBasedDocumentFactory
import voice.core.documentfile.FileBasedDocumentFile
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult
import voice.core.store.Store

@RunWith(AndroidJUnit4::class)
class MediaScannerTest {

  @Test
  fun singleFileDeletion() = test {
    val audiobookFolder = folder("audiobooks")

    val book1 = File(audiobookFolder, "book1")
    val book1Chapters =
      listOf(
        audioFile(book1, "1.mp3"),
        audioFile(book1, "2.mp3"),
        audioFile(book1, "10.mp3"),
      )

    scan(FolderType.Root, audiobookFolder)

    book1Chapters.first().delete()

    scan(FolderType.Root, audiobookFolder)

    assertBookContents(
      BookContentView(
        id = book1,
        chapters = book1Chapters.drop(1),
      ),
    )
  }

  @Test
  fun `a previewed book is scanned without analyzing its files again`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    audioFile(book, "1.mp3")
    audioFile(book, "2.mp3")
    audioFile(book, "3.mp3")

    val preview = previewer.preview(FoundBook(FileBasedDocumentFile(book)))

    assertEquals(
      expected = BookPreview(name = "Book Name", author = "Author", duration = 3.seconds),
      actual = preview,
    )
    assertEquals(expected = 3, actual = analyzeCalls)

    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = 4, actual = analyzeCalls)
    assertBookContents(
      BookContentView(id = book, chapters = book.listFiles()!!.sortedBy { it.name }),
    )
  }

  @Test
  fun `a book in the library is previewed the way the library shows it`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    audioFile(book, "1.mp3")
    audioFile(book, "2.mp3")
    scan(FolderType.Root, audiobookFolder)
    val content = bookContentRepo.get(BookId(book.toUri()))!!
    bookContentRepo.put(content.copy(metadata = content.metadata.copy(author = null)))
    customMetadataRepo.put(CustomMetadata(content.id, name = "Renamed"))
    val analyzeCallsAfterScan = analyzeCalls

    val preview = previewer.preview(FoundBook(FileBasedDocumentFile(book)))

    assertEquals(
      expected = BookPreview(name = "Renamed", author = null, duration = 2.seconds),
      actual = preview,
    )
    assertEquals(expected = analyzeCallsAfterScan, actual = analyzeCalls)
  }

  @Test
  fun metadataPreservedOnDeletion() = test {
    val audiobookFolder = folder("audiobooks")

    val book1 = File(audiobookFolder, "book1")
    val book1Id = BookId(book1.toUri())
    val book1Chapters =
      listOf(
        audioFile(book1, "1.mp3"),
        audioFile(book1, "2.mp3"),
        audioFile(book1, "10.mp3"),
      )

    scan(FolderType.Root, audiobookFolder)

    val contentWithPositionAtLastChapter =
      bookContentRepo
        .get(BookId(book1.toUri()))!!
        .copy(
          currentChapter = ChapterId(book1Chapters.last().toUri()),
          status = BookCategory.CURRENT,
        )
    bookContentRepo.put(contentWithPositionAtLastChapter)

    book1Chapters.forEach { it.toUri().toFile().delete() }

    scan(FolderType.Root, audiobookFolder)

    audioFile(book1, "1.mp3")
    audioFile(book1, "2.mp3")
    audioFile(book1, "10.mp3")

    scan(FolderType.Root, audiobookFolder)

    val content = bookContentRepo.get(book1Id)!!
    assertEquals(expected = true, actual = content.isActive)
    assertEquals(
      expected = contentWithPositionAtLastChapter.currentChapter,
      actual = content.currentChapter,
    )
  }

  @Test
  fun `a book whose folder is left without audio files leaves the library`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter = audioFile(book, "1.mp3")
    File(book, "cover.jpg").writeText("cover")
    scan(FolderType.Root, audiobookFolder)

    check(chapter.delete())
    scan(FolderType.Root, audiobookFolder)

    assertBookContents()
  }

  @Test
  fun `a single folder book leaves the library when its folder is deleted`() = test {
    val book = folder("book")
    audioFile(book, "1.mp3")
    scan(FolderType.SingleFolder, book)

    check(book.deleteRecursively())
    scan(FolderType.SingleFolder, book)

    assertBookContents()
  }

  @Test
  fun multipleRoots() = test {
    val audiobookFolder1 = folder("audiobooks1")

    val topFileBook = audioFile(parent = audiobookFolder1, "test.mp3")

    val book1 = File(audiobookFolder1, "book1")
    val book1Chapters =
      listOf(
        audioFile(book1, "1.mp3"),
        audioFile(book1, "2.mp3"),
        audioFile(book1, "10.mp3"),
      )

    val audiobookFolder2 = folder("audiobooks1")

    val book2 = File(audiobookFolder2, "book2")
    val book2Chapters = listOf(audioFile(book2, "1.mp3"))

    scan(FolderType.Root, audiobookFolder1, audiobookFolder2)

    assertBookContents(
      BookContentView(topFileBook, chapters = listOf(topFileBook)),
      BookContentView(book1, chapters = book1Chapters),
      BookContentView(book2, chapters = book2Chapters),
    )
  }

  @Test
  fun scanRoot() = test {
    val audiobookFolder = folder("audiobooks1")

    val topFileBook = audioFile(parent = audiobookFolder, "test.mp3")

    val book1 = File(audiobookFolder, "book1")
    val book1Chapters =
      listOf(
        audioFile(book1, "1.mp3"),
        audioFile(book1, "2.mp3"),
        audioFile(book1, "10.mp3"),
      )

    val book2 = File(audiobookFolder, "book2")
    val book2Chapters =
      listOf(
        audioFile(book2, "1.mp3"),
        audioFile(book2, "2.mp3"),
        audioFile(book2, "10.mp3"),
      )

    scan(FolderType.Root, audiobookFolder)

    assertBookContents(
      BookContentView(topFileBook, chapters = listOf(topFileBook)),
      BookContentView(book1, chapters = book1Chapters),
      BookContentView(book2, chapters = book2Chapters),
    )
  }

  @Test
  fun `books on a server stay active when the scan doesn't find them`() = test {
    val serverBook = streamedBook("abs://item/remote", chapter = "abs://item/remote/track/1/ino")
    val audiobookFolder = folder("audiobooks")
    audioFile(File(audiobookFolder, "book"), "1.mp3")
    bookContentRepo.put(serverBook)

    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = true, actual = bookContentRepo.get(serverBook.id)!!.isActive)
  }

  @Test
  fun `audio series stay active when the scan doesn't find them`() = test {
    val freeBook = streamedBook("podcast://series/emma", chapter = "https://host.test/emma/1.mp3")
    val audiobookFolder = folder("audiobooks")
    audioFile(File(audiobookFolder, "book"), "1.mp3")
    bookContentRepo.put(freeBook)

    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = true, actual = bookContentRepo.get(freeBook.id)!!.isActive)
  }

  private fun streamedBook(
    id: String,
    chapter: String,
  ) =
    BookContent(
      id = BookId(id),
      playbackSpeed = 1F,
      skipSilence = false,
      isActive = true,
      lastPlayedAt = Instant.fromEpochMilliseconds(0),
      addedAt = Instant.fromEpochMilliseconds(0),
      chapters = listOf(ChapterId(chapter)),
      currentChapter = ChapterId(chapter),
      positionInChapter = 0,
      status = BookCategory.NOT_STARTED,
      gain = 0F,
      metadata =
        BookMetadata(
          name = "Streamed",
          author = null,
          album = null,
          title = null,
          genre = null,
          narrator = null,
          series = null,
          part = null,
          cover = null,
          fileLastModified = null,
        ),
    )

  @Test
  fun scanSingleFile() = test {
    val book = audioFile(parent = folder("audiobooks1"), "test.mp3")
    scan(FolderType.SingleFile, book)
    assertBookContents(
      BookContentView(book, chapters = listOf(book)),
    )
  }

  @Test
  fun scanSingleFolder() = test {
    val folder = folder("book")
    val book = audioFile(parent = folder, "test.mp3")
    scan(FolderType.SingleFolder, folder)
    assertBookContents(
      BookContentView(folder, chapters = listOf(book)),
    )
  }

  @Test
  fun `a book with more files than fit into one book is skipped`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "Book")
    val chapter = audioFile(parent = book, "1.mp3")
    filesThatDontFitIntoOneBook(File(audiobookFolder, "Huge"))

    scan(FolderType.Root, audiobookFolder)

    assertBookContents(BookContentView(book, chapters = listOf(chapter)))
  }

  @Test
  fun newBookReusesFirstChapterMetadata() = test {
    val folder = folder("book")
    audioFile(parent = folder, "1.mp3")
    audioFile(parent = folder, "2.mp3")

    scan(FolderType.SingleFolder, folder)

    assertEquals(expected = 2, actual = analyzeCalls)
  }

  @Test
  fun scanAuthor() = test {
    val audioBooks = folder("audiobooks")

    val book1 = audioFile(parent = audioBooks, "test.mp3")

    val book2 = audioFile(parent = audioBooks, "author1/test.mp3")

    val book3 = File(audioBooks, "author1/book1")
    val book3Chapter1 = audioFile(parent = book3, "c1.mp3")
    val book3Chapter2 = audioFile(parent = book3, "c2.mp3")

    val book4 = File(audioBooks, "author1/book2")
    val book4Chapter1 = audioFile(book4, "a.mp3")

    scan(FolderType.Author, audioBooks)
    assertBookContents(
      BookContentView(book1, chapters = listOf(book1)),
      BookContentView(book2, chapters = listOf(book2)),
      BookContentView(book3, chapters = listOf(book3Chapter1, book3Chapter2)),
      BookContentView(book4, chapters = listOf(book4Chapter1)),
    )
  }

  @Test
  fun scanAuthorParsesEachBookOnce() = test {
    val audioBooks = folder("audiobooks")

    audioFile(parent = audioBooks, "test.mp3")
    audioFile(parent = audioBooks, "author1/test.mp3")
    audioFile(parent = File(audioBooks, "author1/book1"), "c1.mp3")
    audioFile(parent = File(audioBooks, "author1/book1"), "c2.mp3")
    audioFile(parent = File(audioBooks, "author1/book2"), "a.mp3")

    scan(FolderType.Author, audioBooks)

    assertEquals(expected = 4, actual = scannedBooks.size)
  }

  @Test
  fun `progress follows the chapter when a single book becomes a library`() = test {
    val audiobookFolder = folder("audiobooks")
    val book1 = File(audiobookFolder, "book1")
    audioFile(book1, "1.mp3")
    audioFile(book1, "2.mp3")
    val book2 = File(audiobookFolder, "book2")
    audioFile(book2, "1.mp3")
    val book2Chapter2 = audioFile(book2, "2.mp3")

    scan(FolderType.SingleFolder, audiobookFolder)
    val playedAt = Instant.parse("2026-01-01T10:00:00Z")
    play(BookId(audiobookFolder.toUri()), book2Chapter2, position = 500, playedAt = playedAt)

    scan(FolderType.Root, audiobookFolder)

    val book2Content = bookContentRepo.get(BookId(book2.toUri()))!!
    assertEquals(expected = ChapterId(book2Chapter2.toUri()), actual = book2Content.currentChapter)
    assertEquals(expected = 500, actual = book2Content.positionInChapter)
    assertEquals(expected = playedAt, actual = book2Content.lastPlayedAt)
    assertEquals(expected = 1.5F, actual = book2Content.playbackSpeed)
    assertEquals(
      expected = 0,
      actual = bookContentRepo.get(BookId(book1.toUri()))!!.positionInChapter,
    )
  }

  @Test
  fun `joining a finished book and a new file opens the new file`() = test {
    val folder = folder("audiobooks")
    val first = audioFile(folder, "1.mp3")
    scan(FolderType.SingleFile, first)
    val book = bookContentRepo.get(BookId(first.toUri()))!!
    bookContentRepo.put(
      book.copy(status = BookCategory.FINISHED, lastPlayedAt = Instant.fromEpochMilliseconds(5000)),
    )

    val next = audioFile(folder, "2.mp3")
    scan(FolderType.SingleFolder, folder)

    val joined = bookContentRepo.get(BookId(folder.toUri()))!!
    assertEquals(BookCategory.CURRENT, joined.status)
    assertEquals(ChapterId(next.toUri()), joined.currentChapter)
    assertEquals(0L, joined.positionInChapter)
  }

  @Test
  fun `progress follows the most recently played book when a library becomes a single book`() =
    test {
      val audiobookFolder = folder("audiobooks")
      val book1 = File(audiobookFolder, "book1")
      val book1Chapter2 = audioFile(book1, "2.mp3")
      audioFile(book1, "1.mp3")
      val book2 = File(audiobookFolder, "book2")
      val book2Chapter1 = audioFile(book2, "1.mp3")

      scan(FolderType.Root, audiobookFolder)
      play(
        BookId(book1.toUri()),
        book1Chapter2,
        position = 100,
        playedAt = Instant.parse("2026-01-01T10:00:00Z"),
      )
      play(
        BookId(book2.toUri()),
        book2Chapter1,
        position = 200,
        playedAt = Instant.parse("2026-01-02T10:00:00Z"),
      )

      scan(FolderType.SingleFolder, audiobookFolder)

      val content = bookContentRepo.get(BookId(audiobookFolder.toUri()))!!
      assertEquals(expected = ChapterId(book2Chapter1.toUri()), actual = content.currentChapter)
      assertEquals(expected = 200, actual = content.positionInChapter)
    }

  @Test
  fun `the current book and bookmarks follow a book into its new folder mode`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter = audioFile(book, "1.mp3")

    scan(FolderType.SingleFolder, book)
    val oldId = BookId(book.toUri())
    play(oldId, chapter, position = 100, playedAt = Instant.parse("2026-01-01T10:00:00Z"))
    currentBookStore.updateData { oldId }
    val bookmark =
      Bookmark(
        bookId = oldId,
        chapterId = ChapterId(chapter.toUri()),
        title = null,
        time = 100,
        addedAt = Instant.fromEpochMilliseconds(0),
        id = Bookmark.Id.random(),
      )
    db.bookmarkDao().addBookmark(bookmark)

    scan(FolderType.SingleFile, chapter)

    val newId = BookId(chapter.toUri())
    assertEquals(expected = newId, actual = currentBookStore.data.first())
    assertEquals(listOf(bookmark.copy(bookId = newId)), db.bookmarkDao().all())
  }

  @Test
  fun `a book played after the carry over keeps its own progress on the next scan`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter1 = audioFile(book, "1.mp3")
    val chapter2 = audioFile(book, "2.mp3")

    scan(FolderType.SingleFolder, audiobookFolder)
    play(
      BookId(audiobookFolder.toUri()),
      chapter1,
      position = 100,
      playedAt = Instant.parse("2026-01-01T10:00:00Z"),
    )
    scan(FolderType.Root, audiobookFolder)
    play(
      BookId(book.toUri()),
      chapter2,
      position = 300,
      playedAt = Instant.parse("2026-01-02T10:00:00Z"),
    )

    scan(FolderType.Root, audiobookFolder)

    val content = bookContentRepo.get(BookId(book.toUri()))!!
    assertEquals(expected = ChapterId(chapter2.toUri()), actual = content.currentChapter)
    assertEquals(expected = 300, actual = content.positionInChapter)
  }

  @Test
  fun `a rename waits for pause without hiding the playing book or delaying other books`() = test {
    val library = folder("audiobooks")
    val old = File(library, "old")
    audioFile(old, "1.mp3")
    scan(FolderType.Root, library)
    val id = BookId(old.toUri())
    playing = id
    currentBookStore.updateData { id }
    val renamed = File(library, "new")
    check(old.renameTo(renamed))
    val other = audioFile(library, "other.mp3")

    scan(FolderType.Root, library)
    assertEquals(id, currentBookStore.data.first())
    assertEquals(true, bookContentRepo.get(id)?.isActive)
    assertEquals(null, bookContentRepo.get(BookId(renamed.toUri())))
    assertEquals(true, bookContentRepo.get(BookId(other.toUri()))?.isActive)

    playing = null
    rejectSave = true
    scan(FolderType.Root, library)
    assertEquals(id, currentBookStore.data.first())
    assertEquals(true, bookContentRepo.get(id)?.isActive)

    rejectSave = false
    bookRepo.updateBook(id) { it.copy(positionInChapter = 350, status = BookCategory.CURRENT) }
    scan(FolderType.Root, library)
    val newId = BookId(renamed.toUri())
    assertEquals(newId, currentBookStore.data.first())
    assertEquals(350L, bookContentRepo.get(newId)?.positionInChapter)
  }

  @Test
  fun `a rename to a previewed folder uses the files that replaced the preview`() = test {
    val library = folder("audiobooks")
    val old = File(library, "A")
    val chapter = audioFile(old, "1.mp3")
    scan(FolderType.Root, library)
    val id = BookId(old.toUri())
    val at = Instant.parse("2026-01-01T10:00:00Z")
    play(id, chapter, 800, at)
    currentBookStore.updateData { id }
    val note = Bookmark(id, ChapterId(chapter.toUri()), "Note", 700, at, Bookmark.Id.random())
    db.bookmarkDao().addBookmark(note)

    val renamed = File(library, "B")
    val previewed = audioFile(renamed, "1.mp3")
    previewed.appendText("different file")
    duration = 500L
    val _ = previewer.preview(FoundBook(FileBasedDocumentFile(renamed)))
    check(renamed.deleteRecursively())
    check(old.renameTo(renamed))
    duration = 1000L

    playing = id
    scan(FolderType.Root, library)
    assertEquals(id, currentBookStore.data.first())
    assertEquals(500L, chapter(previewed).duration)

    playing = null
    scan(FolderType.Root, library)
    val newId = BookId(renamed.toUri())
    assertEquals(newId, currentBookStore.data.first())
    assertEquals(800L, bookRepo.get(newId)!!.content.positionInChapter)
    assertEquals(1000L, chapter(previewed).duration)
    assertEquals(
      listOf(note.copy(bookId = newId, chapterId = ChapterId(previewed.toUri()))),
      db.bookmarkDao().all(),
    )
  }

  @Test
  fun `a book keeps its progress and bookmarks when its folder is renamed`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    audioFile(book, "1.mp3")
    val chapter2 = audioFile(book, "2.mp3")
    scan(FolderType.Root, audiobookFolder)
    val oldId = BookId(book.toUri())
    play(oldId, chapter2, position = 100, playedAt = Instant.parse("2026-01-01T10:00:00Z"))
    currentBookStore.updateData { oldId }
    val bookmark =
      Bookmark(
        bookId = oldId,
        chapterId = ChapterId(chapter2.toUri()),
        title = null,
        time = 50,
        addedAt = Instant.fromEpochMilliseconds(0),
        id = Bookmark.Id.random(),
      )
    db.bookmarkDao().addBookmark(bookmark)

    val renamed = File(audiobookFolder, "book (2020)")
    check(book.renameTo(renamed))
    scan(FolderType.Root, audiobookFolder)

    val newId = BookId(renamed.toUri())
    val renamedChapter2 = ChapterId(File(renamed, "2.mp3").toUri())
    val content = bookContentRepo.get(newId)!!
    assertEquals(expected = renamedChapter2, actual = content.currentChapter)
    assertEquals(expected = 100, actual = content.positionInChapter)
    assertEquals(expected = newId, actual = currentBookStore.data.first())
    assertEquals(
      listOf(bookmark.copy(bookId = newId, chapterId = renamedChapter2)),
      db.bookmarkDao().all(),
    )
  }

  @Test
  fun `a rename interrupted at each save can finish after a restart`() = test {
    val library = folder("audiobooks")
    val old = File(library, "book")
    val chapter = audioFile(old, "1.mp3")
    audioFile(old, "2.mp3")
    val oldId = BookId(old.toUri())
    val renamed = File(library, "renamed")
    val newId = BookId(renamed.toUri())
    val database = File(folder("database"), "library.db")
    val at = Instant.parse("2026-01-01T10:00:00Z")
    val note = Bookmark(oldId, ChapterId(chapter.toUri()), "Note", 100, at, Bookmark.Id.random())
    val jump =
      ListeningEvent(
        bookId = oldId,
        type = ListeningEvent.Type.Seek,
        source = ListeningEvent.Source.App,
        atMillis = at.toEpochMilliseconds(),
        chapterId = note.chapterId,
        time = 100,
        toChapterId = ChapterId(File(old, "2.mp3").toUri()),
        toTime = 500,
        id = 1,
      )
    val session = ListeningSession(oldId, 0, 1000, 1000, 1000, 0, false, id = 1)
    val tally = ListeningTally(LocalDate.of(2026, 1, 1), oldId, "sleep_timer_night", 1)

    suspend fun TestEnvironment.assertStored(folder: File) {
      val id = BookId(folder.toUri())
      val first = ChapterId(File(folder, "1.mp3").toUri())
      val second = ChapterId(File(folder, "2.mp3").toUri())
      val book = bookRepo.all().single()
      assertEquals(id, book.id)
      assertEquals(200, book.content.positionInChapter)
      assertEquals(1.5F, book.content.playbackSpeed)
      assertEquals("Mine", book.name)
      assertEquals(listOf(note.copy(bookId = id, chapterId = first)), db.bookmarkDao().all())
      assertEquals(
        listOf(jump.copy(bookId = id, chapterId = first, toChapterId = second)),
        db.listeningEventDao().events(id).first(),
      )
      assertEquals(listOf(session.copy(bookId = id)), db.listeningSessionDao().all().first())
      assertEquals(
        listOf(tally.copy(bookId = id)),
        db.listeningTallyDao().ofBooks(listOf(oldId, newId)),
      )
    }

    TestEnvironment(database).use { first ->
      first.scan(FolderType.Root, library)
      first.play(oldId, chapter, 200, at)
      first.currentBookStore.updateData { oldId }
      first.customMetadataRepo.put(CustomMetadata(oldId, name = "Mine"))
      first.db.bookmarkDao().addBookmark(note)
      first.db.listeningEventDao().insert(jump)
      val _ = first.db.listeningSessionDao().upsert(session)
      first.db.listeningTallyDao().add(tally.day, oldId, tally.name, tally.number)
      check(old.renameTo(renamed))

      val writes =
        listOf(
          "INSERT ON content2",
          "INSERT ON bookmark2",
          "UPDATE OF chapterId ON listening_event",
          "UPDATE OF toChapterId ON listening_event",
          "UPDATE ON listening_session",
          "DELETE ON listening_tally",
          "INSERT ON listening_tally",
          "INSERT ON customMetadata",
        )
      val sql = first.db.openHelper.writableDatabase
      for (write in writes) {
        sql.execSQL(
          """
          CREATE TEMP TRIGGER interrupt AFTER $write
          BEGIN SELECT RAISE(ABORT, 'Interrupted move'); END
          """,
        )
        assertFailsWith<SQLiteException>(write) { first.scan(FolderType.Root, library) }
        sql.execSQL("DROP TRIGGER interrupt")
        assertEquals(oldId, first.currentBookStore.data.first())
        assertEquals(null, first.bookContentRepo.get(newId))
        assertEquals(CustomMetadata(newId), first.customMetadataRepo.get(newId))
        first.assertStored(old)
      }
    }

    TestEnvironment(database).use { restarted ->
      restarted.assertStored(old)
      repeat(2) {
        restarted.scan(FolderType.Root, library)
        restarted.assertStored(renamed)
      }
    }
    TestEnvironment(database).use { restarted ->
      restarted.assertStored(renamed)
      restarted.currentBookStore.updateData { oldId }
      restarted.scan(FolderType.Root, library)
      assertEquals(newId, restarted.currentBookStore.data.first())
    }
  }

  @Test
  fun `renaming a split folder keeps the latest position, bookmarks and history`() = test {
    val library = folder("audiobooks")
    val old = File(library, "First")
    val first = audioFile(old, "01.mp3")
    val second = audioFile(old, "02.mp3")
    val id = BookId(old.toUri())
    val secondId = BookId(second.toUri())
    val at = Instant.parse("2026-01-01T10:00:00Z")
    val tally = ListeningTally(LocalDate.of(2026, 1, 1), id, "sleep_timer_night", 1)
    scan(FolderType.Auto, library)
    play(id, first, 200, at)
    val rain = Bookmark(id, ChapterId(first.toUri()), "Rain", 100, at, Bookmark.Id.random())
    db.bookmarkDao().addBookmark(rain)
    db.listeningTallyDao().add(tally.day, id, tally.name, tally.number)

    folderContents.updateData { it + (old.toUri() to FolderContent.Books) }
    scan(FolderType.Auto, library)
    play(secondId, second, 750, at + 1.seconds)
    currentBookStore.updateData { secondId }
    val wind = Bookmark(secondId, ChapterId(second.toUri()), "Wind", 650, at, Bookmark.Id.random())
    db.bookmarkDao().addBookmark(wind)
    val jump =
      ListeningEvent(
        bookId = secondId,
        type = ListeningEvent.Type.Seek,
        source = ListeningEvent.Source.App,
        atMillis = at.toEpochMilliseconds(),
        chapterId = wind.chapterId,
        time = 0,
        toChapterId = wind.chapterId,
        toTime = 750,
        id = 1,
      )
    db.listeningEventDao().insert(jump)

    val renamed = File(library, "Second")
    check(old.renameTo(renamed))
    repeat(2) { scan(FolderType.Auto, library) }

    val book = bookRepo.all().single()
    val renamedFirst = ChapterId(File(renamed, first.name).toUri())
    val renamedSecond = ChapterId(File(renamed, second.name).toUri())
    assertEquals(renamedSecond, book.content.currentChapter)
    assertEquals(750, book.content.positionInChapter)
    assertEquals(book.id, currentBookStore.data.first())
    assertEquals(
      setOf(
        rain.copy(bookId = book.id, chapterId = renamedFirst),
        wind.copy(bookId = book.id, chapterId = renamedSecond),
      ),
      db.bookmarkDao().forBook(book.id).toSet(),
    )
    assertEquals(
      listOf(jump.copy(bookId = book.id, chapterId = renamedSecond, toChapterId = renamedSecond)),
      db.listeningEventDao().forBook(book.id),
    )
    assertEquals(
      listOf(tally.copy(bookId = book.id)),
      db.listeningTallyDao().ofBooks(listOf(id, BookId(first.toUri()), secondId, book.id)),
    )
  }

  @Test
  fun `renaming a split folder back prefers the active parts over old books at the destination`() =
    test {
      val library = folder("audiobooks")
      val renamed = File(library, "Second")
      val old = File(library, "First")
      val first = audioFile(renamed, "01.mp3")
      audioFile(renamed, "02.mp3")
      scan(FolderType.SingleFile, first)
      scan(FolderType.Auto, library)
      check(renamed.renameTo(old))
      val second = File(old, "02.mp3")
      scan(FolderType.Auto, library)
      folderContents.updateData { it + (old.toUri() to FolderContent.Books) }
      scan(FolderType.Auto, library)
      play(BookId(second.toUri()), second, 750, Instant.parse("2026-01-01T10:00:00Z"))

      check(old.renameTo(renamed))
      scan(FolderType.Auto, library)

      assertEquals(750, bookRepo.all().single().content.positionInChapter)
    }

  @Test
  fun `a copy cannot take progress from just one missing part of a split folder`() = test {
    val library = folder("audiobooks")
    val old = File(library, "First")
    audioFile(old, "01.mp3")
    val second = audioFile(old, "02.mp3")
    scan(FolderType.Auto, library)
    folderContents.updateData { it + (old.toUri() to FolderContent.Books) }
    scan(FolderType.Auto, library)
    play(BookId(second.toUri()), second, 750, Instant.parse("2026-01-01T10:00:00Z"))

    val copy = File(library, "Copy")
    audioFile(copy, "01.mp3")
    audioFile(copy, "02.mp3")
    check(second.delete())
    scan(FolderType.Auto, library)

    assertEquals(0, bookRepo.get(BookId(copy.toUri()))!!.content.positionInChapter)
  }

  @Test
  fun `a rename back after a split and merge follows the active book`() = test {
    val library = folder("audiobooks")
    val old = File(library, "A")
    val first = audioFile(old, "1.mp3")
    val second = audioFile(old, "2.mp3")
    scan(FolderType.Root, library)
    scan(FolderType.SingleFile, first, second)
    scan(FolderType.Root, library)
    val renamed = File(library, "B")
    check(old.renameTo(renamed))
    scan(FolderType.Root, library)
    val id = BookId(renamed.toUri())
    val chapter = File(renamed, "2.mp3")
    val at = Instant.parse("2026-01-01T10:00:00Z")
    play(id, chapter, 200, at)
    currentBookStore.updateData { id }
    customMetadataRepo.put(CustomMetadata(id, name = "Mine"))
    val note = Bookmark(id, ChapterId(chapter.toUri()), "Note", 100, at, Bookmark.Id.random())
    db.bookmarkDao().addBookmark(note)

    check(renamed.renameTo(old))
    scan(FolderType.Root, library)

    val book = bookRepo.all().single()
    assertEquals(BookId(old.toUri()), book.id)
    assertEquals(200, book.content.positionInChapter)
    assertEquals("Mine", book.name)
    assertEquals(book.id, currentBookStore.data.first())
    assertEquals(
      listOf(note.copy(bookId = book.id, chapterId = ChapterId(second.toUri()))),
      db.bookmarkDao().all(),
    )
  }

  @Test
  fun `an unplayed book keeps its settings on rename but each split file starts with its own`() =
    test {
      val library = folder("audiobooks")
      val old = File(library, "A")
      audioFile(old, "1.mp3")
      audioFile(old, "2.mp3")
      scan(FolderType.Root, library)
      bookRepo.updateBook(BookId(old.toUri())) {
        it.copy(playbackSpeed = 1.8F, skipSilence = true, gain = 5F)
      }
      val renamed = File(library, "B")
      check(old.renameTo(renamed))

      scan(FolderType.Root, library)

      val moved = bookRepo.all().single().content
      assertEquals(1.8F, moved.playbackSpeed)
      assertEquals(true, moved.skipSilence)
      assertEquals(5F, moved.gain)

      scan(FolderType.SingleFile, File(renamed, "1.mp3"), File(renamed, "2.mp3"))

      assertEquals(2, bookRepo.all().size)
      bookRepo.all().forEach {
        assertEquals(1F, it.content.playbackSpeed)
        assertEquals(false, it.content.skipSilence)
        assertEquals(0F, it.content.gain)
      }
    }

  @Test
  fun `a returning card keeps the speed saved after a rename`() = test {
    val library = folder("audiobooks")
    val old = File(library, "A")
    audioFile(old, "1.mp3")
    scan(FolderType.Root, library)
    val renamed = File(library, "B")
    check(old.renameTo(renamed))
    scan(FolderType.Root, library)
    bookRepo.updateBook(BookId(renamed.toUri())) { it.copy(playbackSpeed = 1.8F) }

    scan(FolderType.Root, folder("empty"))
    scan(FolderType.Root, library)

    assertEquals(1.8F, bookRepo.all().single().content.playbackSpeed)
  }

  @Test
  fun `a later copy cannot claim a move after Room saved it`() = test {
    val library = folder("audiobooks")
    val old = File(library, "A")
    val chapter = audioFile(old, "1.mp3")
    scan(FolderType.Root, library)
    val id = BookId(old.toUri())
    play(id, chapter, 200, Instant.parse("2026-01-01T10:00:00Z"))
    val renamed = File(library, "B")
    check(old.renameTo(renamed))
    scan(FolderType.Root, library)

    currentBookStore.updateData { id }
    audioFile(File(library, "C"), "1.mp3")
    scan(FolderType.Root, library)

    val owner = BookId(renamed.toUri())
    assertEquals(owner, currentBookStore.data.first())
    assertEquals(owner, bookRepo.all().single { it.content.positionInChapter == 200L }.id)
  }

  @Test
  fun `two new copies give the position and selection to the owner of the note`() = test {
    val library = folder("audiobooks")
    val old = File(library, "A")
    val chapter = audioFile(old, "1.mp3")
    scan(FolderType.Root, library)
    val id = BookId(old.toUri())
    val at = Instant.parse("2026-01-01T10:00:00Z")
    play(id, chapter, 200, at)
    currentBookStore.updateData { id }
    db
      .bookmarkDao()
      .addBookmark(Bookmark(id, ChapterId(chapter.toUri()), "Note", 100, at, Bookmark.Id.random()))
    check(old.renameTo(File(library, "B")))
    audioFile(File(library, "C"), "1.mp3")

    scan(FolderType.Root, library)

    val owner = db.bookmarkDao().all().single().bookId
    assertEquals(owner, currentBookStore.data.first())
    assertEquals(2, bookRepo.all().size)
    assertEquals(owner, bookRepo.all().single { it.content.positionInChapter == 200L }.id)
  }

  @Test
  fun `a rename uses the position saved while the scanner reads the new files`() = test {
    val library = folder("audiobooks")
    val old = File(library, "book")
    val chapter = audioFile(old, "1.mp3")
    val oldId = BookId(old.toUri())
    scan(FolderType.Root, library)
    play(oldId, chapter, 100, Instant.parse("2026-01-01T10:00:00Z"))
    val renamed = File(library, "renamed")
    check(old.renameTo(renamed))
    val next = BookId("next")
    currentBookStore.updateData { oldId }
    beforeRead = {
      play(oldId, chapter, 200, Instant.parse("2026-01-01T10:00:01Z"))
      currentBookStore.updateData { next }
    }

    scan(FolderType.Root, library)

    assertEquals(200, bookContentRepo.get(BookId(renamed.toUri()))!!.positionInChapter)
    assertEquals(next, currentBookStore.data.first())
  }

  @Test
  fun `a book renamed back takes the progress from its other name along`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter1 = audioFile(book, "1.mp3")
    audioFile(book, "2.mp3")
    scan(FolderType.Root, audiobookFolder)
    play(
      BookId(book.toUri()),
      chapter1,
      position = 100,
      playedAt = Instant.parse("2026-01-01T10:00:00Z"),
    )
    val renamed = File(audiobookFolder, "book (2020)")
    check(book.renameTo(renamed))
    scan(FolderType.Root, audiobookFolder)
    play(
      BookId(renamed.toUri()),
      File(renamed, "2.mp3"),
      position = 300,
      playedAt = Instant.parse("2026-01-02T10:00:00Z"),
    )

    check(renamed.renameTo(book))
    scan(FolderType.Root, audiobookFolder)

    val content = bookContentRepo.get(BookId(book.toUri()))!!
    assertEquals(expected = ChapterId(File(book, "2.mp3").toUri()), actual = content.currentChapter)
    assertEquals(expected = 300, actual = content.positionInChapter)
  }

  @Test
  fun `a copy in the library keeps its own progress while the other copy is missing`() = test {
    val card = folder("card")
    val original = File(card, "book")
    val originalChapter = audioFile(original, "1.mp3")
    val internal = folder("internal")
    val copy = File(internal, "book")
    audioFile(copy, "1.mp3")
    scan(FolderType.Root, card, internal)
    play(
      BookId(original.toUri()),
      originalChapter,
      position = 100,
      playedAt = Instant.parse("2026-01-01T10:00:00Z"),
    )

    scan(FolderType.Root, internal)

    assertEquals(
      expected = Instant.fromEpochMilliseconds(0),
      actual = bookContentRepo.get(BookId(copy.toUri()))!!.lastPlayedAt,
    )
  }

  @Test
  fun `a book takes what its files say when they change`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter1 = audioFile(book, "1.mp3")
    audioFile(book, "2.mp3")
    scan(FolderType.Root, audiobookFolder)

    album = "New Name"
    artist = "New Author"
    changed(chapter1)
    scan(FolderType.Root, audiobookFolder)

    val content = bookContentRepo.get(BookId(book.toUri()))!!
    assertEquals(expected = "New Name", actual = content.metadata.name)
    assertEquals(expected = "New Name", actual = content.metadata.album)
    assertEquals(expected = "Title", actual = content.metadata.title)
    assertEquals(expected = "New Author", actual = content.metadata.author)
  }

  @Test
  fun `a book is looked through for an embedded cover again when its first file changes`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter1 = audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    val id = BookId(book.toUri())
    val content = bookContentRepo.get(id)!!
    bookContentRepo.put(content.copy(metadata = content.metadata.copy(noEmbeddedCover = true)))

    changed(chapter1)
    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = false, actual = bookContentRepo.get(id)!!.metadata.noEmbeddedCover)
  }

  @Test
  fun `a book keeps the title and author the listener gave it when its files change`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter1 = audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    val id = BookId(book.toUri())
    customMetadataRepo.put(CustomMetadata(id, name = "Mine", author = "My Author"))

    album = "New Name"
    artist = "New Author"
    changed(chapter1)
    scan(FolderType.Root, audiobookFolder)

    val edited = bookRepo.get(id)!!
    assertEquals(expected = "Mine", actual = edited.name)
    assertEquals(expected = "My Author", actual = edited.author)
    assertEquals(expected = "New Name", actual = edited.content.metadata.name)
    assertEquals(expected = "New Author", actual = edited.content.metadata.author)
  }

  @Test
  fun `a book follows its files again once they say what the listener typed`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter1 = audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    val id = BookId(book.toUri())
    customMetadataRepo.put(CustomMetadata(id, author = "Fixed Author"))

    artist = "Fixed Author"
    changed(chapter1)
    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = null, actual = customMetadataRepo.get(id).author)
  }

  @Test
  fun `a book takes its names from the file that comes first now`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter1 = audioFile(book, "1.mp3")
    audioFile(book, "2.mp3")
    scan(FolderType.Root, audiobookFolder)

    album = "New Name"
    check(chapter1.delete())
    scan(FolderType.Root, audiobookFolder)

    assertEquals(
      expected = "New Name",
      actual = bookContentRepo.get(BookId(book.toUri()))!!.metadata.name,
    )
  }

  @Test
  fun `a scan keeps the position saved while it reads the new first chapter`() = test {
    val book = folder("book")
    val id = BookId(book.toUri())
    val first = audioFile(book, "1.mp3")
    val second = audioFile(book, "2.mp3")
    val cover = File(book, "cover.jpg")
    scan(FolderType.SingleFolder, book)

    check(first.delete())
    album = "New Name"
    beforeRead = {
      bookRepo.updateBook(id) {
        it.copy(
          currentChapter = ChapterId(second.toUri()),
          positionInChapter = 500,
          status = BookCategory.CURRENT,
          metadata = it.metadata.copy(cover = cover),
        )
      }
    }
    scan(FolderType.SingleFolder, book)

    val content = bookContentRepo.get(id)!!
    assertEquals("New Name", content.metadata.name)
    assertEquals(cover, content.metadata.cover)
    assertEquals(listOf(ChapterId(second.toUri())), content.chapters)
    assertEquals(500, content.positionInChapter)
  }

  @Test
  fun `a scan keeps newer progress saved just before merging two books`() = test {
    val book = folder("book")
    val id = BookId(book.toUri())
    audioFile(book, "1.mp3")
    scan(FolderType.SingleFolder, book)
    val second = audioFile(book, "2.mp3")
    scan(FolderType.SingleFile, second)
    play(BookId(second.toUri()), second, 100, Instant.parse("2026-01-01T10:00:00Z"))

    beforeSave = {
      bookRepo.updateBook(id) {
        it.copy(
          positionInChapter = 500,
          status = BookCategory.CURRENT,
          lastPlayedAt = Instant.parse("2026-01-02T10:00:00Z"),
        )
      }
    }
    scan(FolderType.SingleFolder, book)

    val content = bookContentRepo.get(id)!!
    assertEquals(2, content.chapters.size)
    assertEquals(content.chapters.first(), content.currentChapter)
    assertEquals(500, content.positionInChapter)
  }

  @Test
  fun `a shorter file keeps the old length until pause and limits the last position on the same file`() =
    test {
      val book = folder("audiobooks")
      val id = BookId(book.toUri())
      audioFile(book, "1.mp3")
      val second = audioFile(book, "2.mp3")
      scan(FolderType.SingleFolder, book)
      play(id, second, 100, Instant.parse("2026-01-01T10:00:00Z"))
      val old = chapter(second)
      duration = 600L
      changed(second)
      playing = id

      val _ = previewer.preview(FoundBook(FileBasedDocumentFile(book)))
      assertEquals(old, chapter(second))
      assertEquals(setOf(id), scan(FolderType.SingleFolder, book))
      assertEquals(old, chapter(second))
      playing = null
      rejectSave = true
      assertEquals(emptySet(), scan(FolderType.SingleFolder, book))
      assertEquals(old, db.chapterDao().chapter(old.id))
      assertEquals(old, chapter(second))

      rejectSave = false
      beforeSave = { bookRepo.updateBook(id) { it.copy(positionInChapter = 800) } }
      scan(FolderType.SingleFolder, book)
      val updated = bookRepo.get(id)!!
      assertEquals(old.id, updated.content.currentChapter)
      assertEquals(600L, updated.content.positionInChapter)
      assertEquals(BookCategory.CURRENT, updated.content.status)
      assertEquals(600L, updated.currentChapter.duration)
      assertEquals(updated.currentChapter, db.chapterDao().chapter(old.id))
    }

  @Test
  fun `new marks on a later file wait for pause even when the chapter ids and lengths stay the same`() =
    test {
      val book = folder("audiobooks")
      val id = BookId(book.toUri())
      audioFile(book, "1.mp3")
      val second = audioFile(book, "2.mp3")
      scan(FolderType.SingleFolder, book)
      val before = bookRepo.get(id)!!
      readBeforeTheUpdate(second)
      val old = chapter(second)
      playing = id

      assertEquals(setOf(id), scan(FolderType.SingleFolder, book))
      assertEquals(old, chapter(second))

      playing = null
      scan(FolderType.SingleFolder, book)
      assertEquals(before.content, bookRepo.get(id)!!.content)
      assertEquals(emptyList(), chapter(second).markData)
    }

  @Test
  fun `a book whose files didn't change isn't analyzed again`() = test {
    val audiobookFolder = folder("audiobooks")
    audioFile(File(audiobookFolder, "book"), "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    val analyzeCallsAfterScan = analyzeCalls

    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = analyzeCallsAfterScan, actual = analyzeCalls)
  }

  @Test
  fun `only files with Vorbis tags need another scan for chapter ranges`() = test {
    val library = folder("audiobooks")
    val book = File(library, "book")
    val vorbis = listOf("OPUS", "flac", "oga", "ogg", "ogx").map { audioFile(book, "1.$it") }
    val mp3 = audioFile(book, "2.mp3")
    scan(FolderType.Root, library)
    for (file in vorbis + mp3) {
      chapterRepo.put(chapter(file).copy(scanVersion = 2))
    }
    val reads = mutableListOf<File>()
    beforeRead = { reads.add(it) }

    scan(FolderType.Root, library)
    scan(FolderType.Root, library)

    assertEquals(vorbis.sorted(), reads.sorted())
  }

  @Test
  fun `a file read before the update is read again`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter = audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    readBeforeTheUpdate(chapter)

    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = "Title", actual = chapter(chapter).name)
    assertEquals(expected = emptyList(), actual = chapter(chapter).markData)
  }

  @Test
  fun `a book takes its names again when its first file is read again after the update`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter = audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    readBeforeTheUpdate(chapter)

    album = "Fixed Name"
    scan(FolderType.Root, audiobookFolder)

    assertEquals(
      expected = "Fixed Name",
      actual = bookContentRepo.get(BookId(book.toUri()))!!.metadata.name,
    )
  }

  @Test
  fun `a first file without a cover is not looked through for one again when it is read again after the update`() =
    test {
      val audiobookFolder = folder("audiobooks")
      val book = File(audiobookFolder, "book")
      val chapter = audioFile(book, "1.mp3")
      scan(FolderType.Root, audiobookFolder)
      val id = BookId(book.toUri())
      val content = bookContentRepo.get(id)!!
      bookContentRepo.put(content.copy(metadata = content.metadata.copy(noEmbeddedCover = true)))
      readBeforeTheUpdate(chapter)

      scan(FolderType.Root, audiobookFolder)

      assertEquals(expected = "Title", actual = chapter(chapter).name)
      assertEquals(expected = true, actual = bookContentRepo.get(id)!!.metadata.noEmbeddedCover)
    }

  @Test
  fun `the position stays when a file is read again`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val id = BookId(book.toUri())
    val chapter = audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    play(id, chapter, position = 18_750_000, playedAt = Instant.parse("2026-01-01T10:00:00Z"))
    readBeforeTheUpdate(chapter)

    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = "Title", actual = chapter(chapter).name)
    val content = bookContentRepo.get(id)!!
    assertEquals(expected = ChapterId(chapter.toUri()), actual = content.currentChapter)
    assertEquals(expected = 18_750_000, actual = content.positionInChapter)
  }

  @Test
  fun `a file on a cloud without network keeps its old chapter until a scan can read it`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter = audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    readBeforeTheUpdate(chapter)

    filesReadable = false
    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = "Garbled", actual = chapter(chapter).name)
    assertBookContents(BookContentView(id = book, chapters = listOf(chapter)))

    filesReadable = true
    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = "Title", actual = chapter(chapter).name)
  }

  @Test
  fun `a changed file that can't be read keeps its old chapter`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val id = BookId(book.toUri())
    val chapter1 = audioFile(book, "1.mp3")
    val chapter2 = audioFile(book, "2.mp3")
    scan(FolderType.Root, audiobookFolder)
    play(id, chapter2, position = 500, playedAt = Instant.parse("2026-01-01T10:00:00Z"))

    changed(chapter2)
    filesReadable = false
    scan(FolderType.Root, audiobookFolder)

    assertBookContents(BookContentView(id = book, chapters = listOf(chapter1, chapter2)))
    val content = bookContentRepo.get(id)!!
    assertEquals(expected = ChapterId(chapter2.toUri()), actual = content.currentChapter)
    assertEquals(expected = 500, actual = content.positionInChapter)
  }

  @Test
  fun `a file read after the update is not read again`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    val chapter = audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    readBeforeTheUpdate(chapter)
    scan(FolderType.Root, audiobookFolder)
    val analyzeCallsAfterScan = analyzeCalls

    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = analyzeCallsAfterScan, actual = analyzeCalls)
  }

  @Test
  fun `a book stored before its names were kept apart keeps only a name the listener gave it`() =
    test {
      val audiobookFolder = folder("audiobooks")
      val named = File(audiobookFolder, "named")
      audioFile(named, "1.mp3")
      val renamed = File(audiobookFolder, "renamed")
      audioFile(renamed, "1.mp3")
      scan(FolderType.Root, audiobookFolder)
      migrated(named, "Book Name")
      migrated(renamed, "Mine")
      val analyzeCallsBefore = analyzeCalls

      scan(FolderType.Root, audiobookFolder)
      scan(FolderType.Root, audiobookFolder)

      assertEquals(expected = null, actual = customMetadataRepo.get(BookId(named.toUri())).name)
      val renamedBook = bookRepo.get(BookId(renamed.toUri()))!!
      assertEquals(expected = "Mine", actual = renamedBook.name)
      assertEquals(expected = "Book Name", actual = renamedBook.content.metadata.name)
      assertEquals(expected = analyzeCallsBefore + 2, actual = analyzeCalls)
    }

  @Test
  fun `a book stored before series were read gets them, also from a file without a modification time`() =
    test {
      val audiobookFolder = folder("audiobooks")
      val book = File(audiobookFolder, "book")
      check(audioFile(book, "1.mp3").setLastModified(0))
      scan(FolderType.Root, audiobookFolder)
      val content = bookContentRepo.get(BookId(book.toUri()))!!
      bookContentRepo.put(
        content.copy(
          metadata = content.metadata.copy(series = null, part = null, fileLastModified = null),
        ),
      )

      scan(FolderType.Root, audiobookFolder)

      val scanned = bookContentRepo.get(BookId(book.toUri()))!!
      assertEquals(expected = "Series", actual = scanned.metadata.series)
      assertEquals(expected = "Part", actual = scanned.metadata.part)
    }

  @Test
  fun `a book whose first file can't be read right now keeps what was read before`() = test {
    val audiobookFolder = folder("audiobooks")
    val book = File(audiobookFolder, "book")
    audioFile(book, "1.mp3")
    scan(FolderType.Root, audiobookFolder)
    val content = bookContentRepo.get(BookId(book.toUri()))!!
    val stored = content.copy(metadata = content.metadata.copy(fileLastModified = null))
    bookContentRepo.put(stored)
    filesReadable = false

    scan(FolderType.Root, audiobookFolder)

    assertEquals(expected = stored, actual = bookContentRepo.get(BookId(book.toUri())))
  }

  @Test
  fun `a book that was never played keeps the name the listener gave it when its folder is renamed`() =
    test {
      val audiobookFolder = folder("audiobooks")
      val book = File(audiobookFolder, "book")
      audioFile(book, "1.mp3")
      scan(FolderType.Root, audiobookFolder)
      customMetadataRepo.put(CustomMetadata(BookId(book.toUri()), name = "Mine"))

      val renamed = File(audiobookFolder, "book (2020)")
      check(book.renameTo(renamed))
      scan(FolderType.Root, audiobookFolder)

      assertEquals(expected = "Mine", actual = bookRepo.get(BookId(renamed.toUri()))!!.name)
    }

  @Test
  fun `a book that is slow to read does not hold up the others`() = test {
    val audiobookFolder = folder("audiobooks")
    val slowBook = File(audiobookFolder, "slow")
    val slowFile = audioFile(slowBook, "1.mp3")
    val quickBook = File(audiobookFolder, "quick")
    audioFile(quickBook, "1.mp3")
    audioFile(quickBook, "2.mp3")
    val slowFileRead = CompletableDeferred<Unit>()
    beforeRead = { if (it == slowFile) slowFileRead.await() }

    coroutineScope {
      launch { scan(FolderType.Root, audiobookFolder) }
      bookContentRepo.flow().first { books -> books.any { it.id == BookId(quickBook.toUri()) } }
      slowFileRead.complete(Unit)
    }

    assertBookContents(
      BookContentView(id = slowBook, chapters = listOf(slowFile)),
      BookContentView(id = quickBook, chapters = quickBook.listFiles()!!.sortedBy { it.name }),
    )
  }

  @Test
  fun `Woolf with two books and files with the artist tag Virginia Woolf is two books by Virginia Woolf`() =
    test {
      val library = folder("audiobooks")
      audioFile(File(library, "Woolf/Mrs Dalloway"), "01.mp3")
      audioFile(File(library, "Woolf/To the Lighthouse"), "01.mp3")
      artist = "Virginia Woolf"

      scan(FolderType.Auto, library)

      assertEquals(
        expected = listOf("Virginia Woolf", "Virginia Woolf"),
        actual = bookRepo.all().map { it.author },
      )
    }

  @Test
  fun `books without tags take their author and series from their folders`() = test {
    val library = folder("audiobooks")
    audioFile(File(library, "Woolf/Mrs Dalloway"), "01.mp3")
    audioFile(File(library, "Rowling/Harry Potter/1 Philosopher's Stone"), "01.mp3")
    audioFile(File(library, "Rowling/Harry Potter/2 Chamber of Secrets"), "01.mp3")
    artist = null
    series = null
    part = null

    scan(FolderType.Auto, library)

    assertEquals(
      expected =
        setOf(
          listOf("Woolf", null, null),
          listOf("Rowling", "Harry Potter", "1"),
          listOf("Rowling", "Harry Potter", "2"),
        ),
      actual = bookRepo.all().map { listOf(it.author, it.series, it.part) }.toSet(),
    )
  }

  @Test
  fun `a series from the tags keeps its own part`() = test {
    val library = folder("audiobooks")
    audioFile(File(library, "Harry Potter/1 Philosopher's Stone"), "01.mp3")
    audioFile(File(library, "Harry Potter/2 Chamber of Secrets"), "01.mp3")
    series = "Wizarding World"
    part = null

    scan(FolderType.Auto, library)

    assertEquals(
      expected =
        listOf<List<String?>>(listOf("Wizarding World", null), listOf("Wizarding World", null)),
      actual = bookRepo.all().map { listOf(it.series, it.part) },
    )
  }

  @Test
  fun `a series by accident that is joined in the preview is one book`() = test {
    val library = folder("audiobooks")
    val swarm = File(library, "The Swarm")
    audioFile(File(swarm, "Part 1 - The Beginning"), "01.mp3")
    audioFile(File(swarm, "Part 2 - The Escape"), "01.mp3")
    scan(FolderType.Auto, library)
    assertEquals(expected = 2, actual = bookRepo.all().size)

    folderContents.updateData { it + (swarm.toUri() to FolderContent.Book) }
    scan(FolderType.Auto, library)

    assertEquals(expected = listOf(BookId(swarm.toUri())), actual = bookRepo.all().map { it.id })
  }

  @Test
  fun `a book with 160 episodes that is split in the preview is 160 books`() = test {
    val library = folder("audiobooks")
    val episodes = File(library, "Die drei")
    repeat(160) { audioFile(episodes, "Folge ${(it + 1).toString().padStart(3, '0')}.mp3") }
    series = null
    part = null
    scan(FolderType.Auto, library)
    assertEquals(
      expected = listOf(BookId(episodes.toUri())),
      actual = bookRepo.all().map { it.id },
    )

    folderContents.updateData { it + (episodes.toUri() to FolderContent.Books) }
    scan(FolderType.Auto, library)

    val books = bookRepo.all()
    assertEquals(expected = 160, actual = books.size)
    assertEquals(expected = setOf<String?>("Die drei"), actual = books.map { it.series }.toSet())
    assertEquals(
      expected = (1..160).map { it.toString() }.toSet(),
      actual = books.map { it.part }.toSet(),
    )
  }

  @Test
  fun `the book of the playing file plays on at its place when its folder is split in the preview`() =
    test {
      val library = folder("audiobooks")
      val episodes = File(library, "Die drei")
      audioFile(episodes, "Folge 001.mp3")
      val second = audioFile(episodes, "Folge 002.mp3")
      audioFile(episodes, "Folge 003.mp3")
      scan(FolderType.Auto, library)
      val playedAt = Instant.parse("2026-01-01T10:00:00Z")
      play(BookId(episodes.toUri()), second, position = 500, playedAt = playedAt)
      currentBookStore.updateData { BookId(episodes.toUri()) }
      customMetadataRepo.put(CustomMetadata(BookId(episodes.toUri()), name = "My name"))

      folderContents.updateData { it + (episodes.toUri() to FolderContent.Books) }
      scan(FolderType.Auto, library)

      val playing = BookId(second.toUri())
      assertEquals(expected = playing, actual = currentBookStore.data.first())
      val content = bookContentRepo.get(playing)!!
      assertEquals(expected = 500, actual = content.positionInChapter)
      assertEquals(expected = playedAt, actual = content.lastPlayedAt)
      val others = bookRepo.all().filter { it.id != playing }
      assertEquals(expected = listOf(0L, 0L), actual = others.map { it.content.positionInChapter })
      assertEquals(expected = 0, actual = bookRepo.all().count { it.custom.name != null })
    }

  @Test
  fun `a repeated split leaves both playlists alone and can repair an interrupted selection`() =
    test {
      val book = folder("audiobooks")
      val first = audioFile(book, "1.mp3")
      val second = audioFile(book, "2.mp3")
      val old = BookId(book.toUri())
      val selected = BookId(second.toUri())
      scan(FolderType.SingleFolder, book)
      play(old, second, 400, Instant.parse("2026-01-01T10:00:00Z"))
      currentBookStore.updateData { old }
      scan(FolderType.SingleFile, first, second)
      assertEquals(selected, currentBookStore.data.first())

      currentBookStore.updateData { old }
      scan(FolderType.SingleFile, first, second)
      assertEquals(selected, currentBookStore.data.first())

      beforeSave = { error("unchanged split") }
      playing = selected
      assertEquals(emptySet(), scan(FolderType.SingleFile, first, second))
      playing = null
      scan(FolderType.SingleFile, first, second)
      assertEquals(400L, bookRepo.get(selected)!!.content.positionInChapter)
    }

  @Test
  fun `a split and a repeated merge keep both notes and count each night once`() = test {
    val library = folder("audiobooks")
    val book = File(library, "Emma")
    val first = audioFile(book, "01.mp3")
    val second = audioFile(book, "02.mp3")
    val id = BookId(book.toUri())
    val firstId = BookId(first.toUri())
    val secondId = BookId(second.toUri())
    val at = Instant.parse("2026-01-01T10:00:00Z")
    val notes =
      listOf(first, second).map {
        Bookmark(id, ChapterId(it.toUri()), "Note", 100, at, Bookmark.Id.random())
      }
    val tally = ListeningTally(LocalDate.of(2026, 1, 1), id, "sleep_timer_night", 1)
    val ids = listOf(id, firstId, secondId)
    scan(FolderType.SingleFolder, book)
    play(id, second, 200, at)
    notes.forEach { db.bookmarkDao().addBookmark(it) }
    db.listeningTallyDao().add(tally.day, id, tally.name, tally.number)

    scan(FolderType.SingleFile, first, second)

    assertEquals(
      setOf(notes[0].copy(bookId = firstId), notes[1].copy(bookId = secondId)),
      db.bookmarkDao().all().toSet(),
    )
    assertEquals(listOf(tally.copy(bookId = secondId)), db.listeningTallyDao().ofBooks(ids))
    db.listeningTallyDao().add(tally.day, firstId, tally.name, tally.number)
    play(firstId, first, 500, Instant.parse("2026-01-01T11:00:00Z"))

    repeat(2) {
      scan(FolderType.SingleFolder, book)
      assertEquals(notes.toSet(), db.bookmarkDao().all().toSet())
      assertEquals(listOf(tally.copy(number = 2)), db.listeningTallyDao().ofBooks(ids))
      assertEquals(500, bookRepo.all().single().content.positionInChapter)
    }
  }

  @Test
  fun `a folder split by accident that is joined in the preview is back at its place`() = test {
    val library = folder("audiobooks")
    val book = File(library, "Emma")
    audioFile(book, "01.mp3")
    val second = audioFile(book, "02.mp3")
    scan(FolderType.Auto, library)
    val id = BookId(book.toUri())
    play(id, second, position = 500, playedAt = Instant.parse("2026-01-01T10:00:00Z"))

    folderContents.updateData { it + (book.toUri() to FolderContent.Books) }
    scan(FolderType.Auto, library)
    assertEquals(expected = 2, actual = bookRepo.all().size)
    folderContents.updateData { it + (book.toUri() to FolderContent.Book) }
    scan(FolderType.Auto, library)

    val content = bookRepo.all().single().content
    assertEquals(expected = id, actual = content.id)
    assertEquals(expected = ChapterId(second.toUri()), actual = content.currentChapter)
    assertEquals(expected = 500, actual = content.positionInChapter)
  }

  @Test
  fun `a series from one folder that is joined is one book at the place of the book that played last`() =
    test {
      val library = folder("audiobooks")
      val swarm = File(library, "The Swarm")
      val beginning = File(swarm, "Part 1 - The Beginning")
      val beginningChapter = audioFile(beginning, "01.mp3")
      val escape = File(swarm, "Part 2 - The Escape")
      audioFile(escape, "01.mp3")
      val escapeChapter = audioFile(escape, "02.mp3")
      scan(FolderType.Auto, library)
      play(
        BookId(beginning.toUri()),
        beginningChapter,
        position = 100,
        playedAt = Instant.parse("2026-01-01T10:00:00Z"),
      )
      play(
        BookId(escape.toUri()),
        escapeChapter,
        position = 200,
        playedAt = Instant.parse("2026-01-02T10:00:00Z"),
      )
      currentBookStore.updateData { BookId(escape.toUri()) }

      folderContents.updateData { it + (swarm.toUri() to FolderContent.Book) }
      scan(FolderType.Auto, library)

      val book = bookRepo.all().single()
      assertEquals(expected = BookId(swarm.toUri()), actual = book.id)
      assertEquals(
        expected = ChapterId(escapeChapter.toUri()),
        actual = book.content.currentChapter,
      )
      assertEquals(expected = 200, actual = book.content.positionInChapter)
      assertEquals(expected = book.id, actual = currentBookStore.data.first())
    }

  @Test
  fun `an update changes nothing for listeners with folders`() = test {
    val library = folder("audiobooks")
    audioFile(File(library, "Woolf/Mrs Dalloway"), "01.mp3")
    audioFile(File(library, "Woolf/To the Lighthouse"), "01.mp3")

    scan(FolderType.Root, library)

    assertEquals(
      expected = listOf(BookId(File(library, "Woolf").toUri())),
      actual = bookRepo.all().map { it.id },
    )
    assertEquals(expected = emptyMap(), actual = folderContents.data.first())
  }

  @Test
  fun `Folge 063 with the album Die drei and the title Folge 63 Monster-Wolken in a split folder is a book Folge 63 Monster-Wolken in the series Hoerspiele`() =
    test {
      val library = folder("audiobooks")
      val episodes = File(library, "Hoerspiele")
      audioFile(episodes, "Folge 063.mp3")
      audioFile(episodes, "Folge 064.mp3")
      album = "Die drei ???"
      titles["Folge 063.mp3"] = "Folge 63: Monster-Wolken"
      titles["Folge 064.mp3"] = "Folge 64: Geisterstadt"
      series = null
      part = null
      folderContents.updateData { mapOf(episodes.toUri() to FolderContent.Books) }

      scan(FolderType.Auto, library)

      val book = bookRepo.get(BookId(File(episodes, "Folge 063.mp3").toUri()))!!
      assertEquals(expected = "Folge 63: Monster-Wolken", actual = book.name)
      assertEquals(expected = "Hoerspiele", actual = book.series)
    }

  @Test
  fun `a book from a single file that was read before, named after its album, gets its own title at the next scan`() =
    test {
      val library = folder("audiobooks")
      val file = audioFile(library, "Emma.mp3")
      audioFile(library, "Persuasion.mp3")
      album = "Jane Austen Collection"
      titles["Emma.mp3"] = "Emma"
      folderContents.updateData { mapOf(library.toUri() to FolderContent.Books) }
      scan(FolderType.Auto, library)
      val id = BookId(file.toUri())
      val content = bookContentRepo.get(id)!!
      bookContentRepo.put(content.copy(metadata = content.metadata.copy(name = album)))

      scan(FolderType.Auto, library)

      assertEquals(expected = "Emma", actual = bookRepo.get(id)!!.name)
    }

  @Test
  fun `in the preview, after a split of Die drei with files with titles of their own, each read row shows its own title`() =
    test {
      val library = folder("audiobooks")
      val episodes = File(library, "Die drei")
      val first = audioFile(episodes, "Folge 001.mp3")
      val second = audioFile(episodes, "Folge 002.mp3")
      album = "Die drei ???"
      titles["Folge 001.mp3"] = "Folge 1: Der Super-Papagei"
      titles["Folge 002.mp3"] = "Folge 2: Der Phantomsee"
      val folder = FileBasedDocumentFile(episodes)

      val names =
        listOf(first, second).map {
          previewer.preview(FoundBook(FileBasedDocumentFile(it), folder = folder))!!.name
        }

      assertEquals(
        expected = listOf("Folge 1: Der Super-Papagei", "Folge 2: Der Phantomsee"),
        actual = names,
      )
    }

  @Test
  fun `a file with the album Dune and the title Track 01 in a split folder is a book Dune`() =
    test {
      assertEquals(expected = "Dune", actual = nameOfSingleFile(album = "Dune", title = "Track 01"))
    }

  @Test
  fun `a file with the album Dune and the title 1 is a book Dune`() = test {
    assertEquals(expected = "Dune", actual = nameOfSingleFile(album = "Dune", title = "1"))
  }

  @Test
  fun `a file without a title tag, with the album Dune, is a book Dune`() = test {
    assertEquals(expected = "Dune", actual = nameOfSingleFile(album = "Dune", title = null))
  }

  @Test
  fun `a file without a title tag and without an album is named after its file`() = test {
    assertEquals(expected = "Emma", actual = nameOfSingleFile(album = null, title = null))
  }

  @Test
  fun `Emma and Persuasion directly in the chosen folder, both with the album Jane Austen Collection and titles of their own, are two books Emma and Persuasion without a series`() =
    test {
      val library = folder("audiobooks")
      audioFile(library, "Emma.mp3")
      audioFile(library, "Persuasion.mp3")
      album = "Jane Austen Collection"
      titles["Emma.mp3"] = "Emma"
      titles["Persuasion.mp3"] = "Persuasion"
      series = null
      part = null
      folderContents.updateData { mapOf(library.toUri() to FolderContent.Books) }

      scan(FolderType.Auto, library)

      assertEquals(
        expected = setOf<Pair<String, String?>>("Emma" to null, "Persuasion" to null),
        actual = bookRepo.all().map { it.name to it.series }.toSet(),
      )
    }

  @Test
  fun `a book from a single file that the listener renamed to Mein Buch stays Mein Buch`() = test {
    val library = folder("audiobooks")
    val file = audioFile(library, "Emma.mp3")
    audioFile(library, "Persuasion.mp3")
    titles["Emma.mp3"] = "Emma"
    folderContents.updateData { mapOf(library.toUri() to FolderContent.Books) }
    scan(FolderType.Auto, library)
    customMetadataRepo.put(CustomMetadata(BookId(file.toUri()), name = "Mein Buch"))

    changed(file)
    scan(FolderType.Auto, library)

    assertEquals(expected = "Mein Buch", actual = bookRepo.get(BookId(file.toUri()))!!.name)
  }

  @Test
  fun `a folder as one book, with files with the album Dune and titles of their own, is a book Dune`() =
    test {
      val library = folder("audiobooks")
      val dune = File(library, "Dune")
      audioFile(dune, "01.mp3")
      audioFile(dune, "02.mp3")
      audioFile(library, "Hobbit.mp3")
      album = "Dune"
      titles["01.mp3"] = "Arrakis"

      scan(FolderType.Auto, library)

      assertEquals(expected = "Dune", actual = bookRepo.get(BookId(dune.toUri()))!!.name)
    }

  @Test
  fun `a file with an album and a title of its own in a folder with a layout keeps the name of the album`() =
    test {
      val library = folder("audiobooks")
      val file = audioFile(library, "Emma.mp3")
      audioFile(library, "Persuasion.mp3")
      album = "Jane Austen Collection"
      titles["Emma.mp3"] = "Emma"
      series = null

      scan(FolderType.Root, library)

      val book = bookRepo.get(BookId(file.toUri()))!!
      assertEquals(expected = "Jane Austen Collection", actual = book.name)
      assertEquals(expected = null, actual = book.series)
    }

  @Test
  fun `a file added on its own with an album and a title of its own keeps the name of the album`() =
    test {
      val library = folder("audiobooks")
      val file = audioFile(library, "Emma.mp3")
      album = "Jane Austen Collection"
      titles["Emma.mp3"] = "Emma"
      series = null

      scan(FolderType.SingleFile, file)

      assertEquals(
        expected = "Jane Austen Collection",
        actual = bookRepo.get(BookId(file.toUri()))!!.name,
      )
    }

  private fun test(test: suspend TestEnvironment.() -> Unit) {
    runTest {
      TestEnvironment().use { test(it) }
    }
  }

  private class TestEnvironment(database: File? = null) : Closeable {

    val db =
      (if (database == null) {
          Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDb::class.java,
          )
        } else {
          Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDb::class.java,
            database.path,
          )
        })
        .allowMainThreadQueries()
        .build()
    val bookContentRepo = BookContentRepoImpl(db.bookContentDao())
    val customMetadataRepo = CustomMetadataRepoImpl(db.customMetadataDao())
    val chapterRepo = ChapterRepoImpl(db.chapterDao())
    private val mediaAnalyzer = mockk<MediaAnalyzer>()
    var analyzeCalls = 0
    var duration = 1000L
    var album = "Book Name"
    var artist: String? = "Author"
    var series: String? = "Series"

    val albums = mutableMapOf<String, String?>()
    val titles = mutableMapOf<String, String?>()
    var part: String? = "Part"
    val folderContents = FolderContentStore(Store(emptyMap<Uri, FolderContent>()))
    var filesReadable = true
    var beforeRead: suspend (File) -> Unit = {}
    var beforeSave: suspend () -> Unit = {}
    var playing: BookId? = null
    var rejectSave = false
    private val scannedBooksRepo =
      ScannedBookRepoImpl(db, bookContentRepo, customMetadataRepo, chapterRepo)
    val currentBookStore = Store<BookId?>(null)
    private val scannedRepo = ScannedBooksRecordingRepo(bookContentRepo)
    val bookRepo = BookRepositoryImpl(chapterRepo, bookContentRepo, customMetadataRepo)
    val scannedBooks: List<BookId>
      get() = scannedRepo.scannedBooks

    private val scanner =
      MediaScanner(
        contentRepo = scannedRepo,
        bookRepo = bookRepo,
        chapterParser =
          ChapterParser(
            chapterRepo = chapterRepo,
            mediaAnalyzer = mediaAnalyzer,
          ),
        bookParser =
          BookParser(
            mediaAnalyzer = mediaAnalyzer,
            fileFactory = FileBasedDocumentFactory,
          ),
        deviceHasPermissionBug = mockk(),
        progressCarryOver =
          ProgressCarryOver(
            scannedBooks =
              ScannedBookRepo { previous, scanned, move, replacements ->
                beforeSave()
                scannedBooksRepo.save(previous, scanned, move, replacements)
              },
            currentBookStore = CurrentBookStore(currentBookStore) { true },
            playback =
              FileChangePlayback { ids, save ->
                when {
                  playing in ids -> FileChangeResult.Deferred
                  rejectSave -> FileChangeResult.Rejected
                  save() -> FileChangeResult.Saved
                  else -> FileChangeResult.Rejected
                }
              },
          ),
        chapterRepo = chapterRepo,
        bookFinder = BookFinder(folderContents),
      )

    val previewer =
      BookPreviewerImpl(
        contentRepo = bookContentRepo,
        customMetadataRepo = customMetadataRepo,
        chapterParser =
          ChapterParser(
            chapterRepo = ChapterRepoImpl(db.chapterDao()),
            mediaAnalyzer = mediaAnalyzer,
          ),
        bookParser =
          BookParser(
            mediaAnalyzer = mediaAnalyzer,
            fileFactory = FileBasedDocumentFactory,
          ),
      )

    private val root: File = Files.createTempDirectory(this::class.java.canonicalName!!).toFile()

    @IgnorableReturnValue
    suspend fun scan(
      type: FolderType = FolderType.Root,
      vararg roots: File,
    ): Set<BookId> = scanner.scan(mapOf(type to roots.map(::FileBasedDocumentFile)))

    suspend fun migrated(
      book: File,
      name: String,
    ) {
      val content = bookContentRepo.get(BookId(book.toUri()))!!
      bookContentRepo.put(
        content.copy(metadata = content.metadata.copy(name = name, fileLastModified = null)),
      )
      customMetadataRepo.put(CustomMetadata(content.id, name = name))
    }

    @IgnorableReturnValue
    fun audioFile(
      parent: File,
      name: String,
    ): File {
      return File(parent, name).also {
        it.parentFile?.mkdirs()
        check(it.createNewFile())
        check(FileBasedDocumentFile(it).isAudioFile())
        it.writeText(name)
      }
    }

    init {
      coEvery { mediaAnalyzer.analyze(any()) } coAnswers
        {
          analyzeCalls++
          val read = firstArg<CachedDocumentFile>().uri.toFile()
          beforeRead(read)
          if (!filesReadable) return@coAnswers null
          Metadata(
            duration = duration,
            artist = artist,
            album = if (read.name in albums) albums[read.name] else album,
            fileName = read.nameWithoutExtension,
            chapters = emptyList(),
            title = if (read.name in titles) titles[read.name] else "Title",
            genre = "Genre",
            narrator = "Narrator",
            series = series,
            part = part,
          )
        }
    }

    suspend fun nameOfSingleFile(
      album: String?,
      title: String?,
    ): String {
      val library = folder("audiobooks")
      val file = audioFile(library, "Emma.mp3")
      audioFile(library, "Persuasion.mp3")
      albums["Emma.mp3"] = album
      titles["Emma.mp3"] = title
      folderContents.updateData { mapOf(library.toUri() to FolderContent.Books) }
      scan(FolderType.Auto, library)
      return bookRepo.get(BookId(file.toUri()))!!.name
    }

    suspend fun play(
      id: BookId,
      chapter: File,
      position: Long,
      playedAt: Instant,
    ) {
      val content = bookContentRepo.get(id)!!
      bookContentRepo.put(
        content.copy(
          currentChapter = ChapterId(chapter.toUri()),
          positionInChapter = position,
          status = BookCategory.CURRENT,
          lastPlayedAt = playedAt,
          playbackSpeed = 1.5F,
        ),
      )
    }

    suspend fun readBeforeTheUpdate(file: File) {
      chapterRepo.put(
        chapter(file)
          .copy(
            name = "Garbled",
            markData = listOf(MarkData(startMs = 0, name = "Garbled")),
            scanVersion = 0,
          ),
      )
    }

    suspend fun chapter(file: File): Chapter = chapterRepo.get(ChapterId(file.toUri()))!!

    fun changed(file: File) {
      check(file.setLastModified(file.lastModified() + 60_000))
    }

    // perf: long names, so fewer files are needed
    fun filesThatDontFitIntoOneBook(parent: File) {
      val folder = File(parent, "a".repeat(200)).also { it.mkdirs() }
      var bytes = 0
      var index = 0
      while (bytes <= MAX_CHAPTER_IDS_BYTES) {
        val file = File(folder, "${index++}".padStart(200, '0') + ".mp3")
        check(file.createNewFile())
        bytes += ChapterId(file.toUri()).value.length + 3
      }
    }

    fun folder(name: String): File {
      return File(root, name).also { it.mkdirs() }
    }

    suspend fun assertBookContents(vararg expected: BookContentView) {
      bookRepo
        .all()
        .map {
          BookContentView(
            id = it.id.toUri().toFile(),
            chapters =
              it.content.chapters.map { chapter ->
                chapter.toUri().toFile()
              },
          )
        }
        .let { actual ->
          assertEquals(
            expected = expected.sortedBy { it.id },
            actual = actual.sortedBy { it.id },
          )
        }
    }

    override fun close() {
      db.close()
      root.deleteRecursively()
    }
  }

  data class BookContentView(
    val id: File,
    val chapters: List<File>,
  )

  private class ScannedBooksRecordingRepo(private val delegate: BookContentRepo) :
    BookContentRepo by delegate {

    val scannedBooks = mutableListOf<BookId>()

    override suspend fun setAllInactiveExcept(ids: List<BookId>) {
      scannedBooks += ids
      delegate.setAllInactiveExcept(ids)
    }
  }
}
