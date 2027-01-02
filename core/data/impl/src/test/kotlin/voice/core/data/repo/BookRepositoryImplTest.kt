package voice.core.data.repo

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.runner.RunWith
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.BookPosition
import voice.core.data.Bookmark
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.ListeningEvent
import voice.core.data.audioSeriesId
import voice.core.data.repo.internals.AppDb
import voice.core.data.repo.internals.dao.BookContentDao

@RunWith(AndroidJUnit4::class)
class BookRepositoryImplTest {

  private val db =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDb::class.java)
      .allowMainThreadQueries()
      .build()
  private val contentRepo = BookContentRepoImpl(db.bookContentDao())
  private val customMetadataRepo = CustomMetadataRepoImpl(db.customMetadataDao())
  private val chapterRepo = ChapterRepoImpl(db.chapterDao())
  private val repo = BookRepositoryImpl(chapterRepo, contentRepo, customMetadataRepo)
  private val notes = BookmarkRepoImpl(db.bookmarkDao(), db, Clock.System, contentRepo, chapterRepo)

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun `a new duration reaches current collectors when all book fields stay the same`() = runTest {
    val book = content(name = "Dune", author = "Herbert")
    val files = FileChangeRepoImpl(db, contentRepo, chapterRepo)
    chapterRepo.put(chapter())
    contentRepo.put(book)
    assertEquals(1000L, repo.get(book.id)?.duration)
    val single = mutableListOf<Long>()
    val library = mutableListOf<Long>()
    backgroundScope.launch {
      repo.flow(book.id).collect { single += it!!.duration }
    }
    backgroundScope.launch {
      repo.flow().collect { library += it.single().duration }
    }
    testScheduler.runCurrent()
    assertEquals(listOf(1000L), single)
    assertEquals(single, library)

    assertTrue(
      files.replace(book, listOf(chapter().copy(duration = 2000)), { _, _ -> null }) { it },
    )

    testScheduler.runCurrent()
    assertEquals(listOf(1000L, 2000L), single)
    assertEquals(single, library)
  }

  private val opening = chapter().copy(duration = 30_000)
  private val ending = chapter().copy(id = ChapterId("ending"), duration = 60_000)

  @Test
  fun `catalog series keep separate bookmarks for the same episode`() = runTest {
    val guest = chapter().copy(id = ChapterId("https://media.test/guest.mp3"), duration = 60_000)
    fun series(name: String) =
      content(name, "Author")
        .copy(
          id = audioSeriesId(name),
          chapters = listOf(guest.id),
          currentChapter = guest.id,
          positionInChapter = 35_000,
          status = BookCategory.CURRENT,
        )
    val river = series("River")
    val forest = series("Forest")
    chapterRepo.put(guest)
    contentRepo.put(river)
    val signal = notes.addBookmarkAtBookPosition(repo.get(river.id)!!, "Signal")
    contentRepo.put(forest)

    assertEquals(emptyList(), notes.bookmarksFlow(forest).first())
    val other = notes.addBookmarkAtBookPosition(repo.get(forest.id)!!, "Other")
    assertEquals(listOf(other), notes.bookmarksFlow(forest).first())
    notes.updateBookmark(other.id) { it.copy(title = "Edited") }
    val deleted = checkNotNull(notes.deleteBookmark(other.id))
    assertEquals(emptyList(), notes.bookmarks(forest))
    assertEquals(listOf(signal), notes.bookmarks(river))
    notes.restoreBookmark(deleted)
    assertEquals(listOf(other.copy(title = "Edited")), notes.bookmarks(forest))
    assertEquals(listOf(signal), notes.bookmarks(river))
  }

  @Test
  fun `a catalog series hides bookmarks for removed episodes`() = runTest {
    val series = content("River", "Author").copy(id = audioSeriesId("river"))
    val note = Bookmark(series.id, ending.id, "Note", 400, series.addedAt, Bookmark.Id.random())
    db.bookmarkDao().addBookmark(note)

    assertEquals(emptyList(), notes.bookmarks(series))
  }

  @Test
  fun `a local bookmark follows its file when a book splits`() = runTest {
    val part = content("Part", "Author")
    val note =
      Bookmark(
        BookId("original"),
        part.currentChapter,
        "Note",
        400,
        part.addedAt,
        Bookmark.Id.random(),
      )
    db.bookmarkDao().addBookmark(note)

    assertEquals(listOf(note), notes.bookmarks(part))
  }

  @Test
  fun `a bookmark at the next file start blocks a move to the same second at save time`() =
    runTest {
      val book =
        content(name = "Opening", author = "Author")
          .copy(id = BookId("abs://item/owner/item"), chapters = listOf(opening.id, ending.id))
      chapterRepo.put(listOf(opening, ending))
      contentRepo.put(book)
      val note = Bookmark(book.id, opening.id, "Move", 15_000, book.addedAt, Bookmark.Id.random())
      val other =
        note.copy(id = Bookmark.Id.random(), chapterId = ending.id, time = 500, title = "Third")
      db.bookmarkDao().addBookmark(note)
      db.bookmarkDao().addBookmark(other)

      notes.updateBookmark(note.id) { it.copy(time = opening.duration, title = "Edited") }

      assertEquals(note.copy(title = "Edited"), db.bookmarkDao().get(note.id))
      assertEquals(other, db.bookmarkDao().get(other.id))
      notes.updateBookmark(note.id) { it.copy(time = 0) }
      assertEquals(0L, db.bookmarkDao().get(note.id)?.time)
    }

  @Test
  fun `undo keeps the book time when the server reverses the files`() = runTest {
    checkUndo(listOf(ending, opening), BookPosition(opening.id, 15_000))
  }

  @Test
  fun `undo follows the file when local files change order`() = runTest {
    checkUndo(listOf(ending, opening), BookPosition(ending.id, 45_000), bookId = BookId("local"))
  }

  @Test
  fun `undo keeps the time in an episode when its address changes and the first episode disappears`() =
    runTest {
      val moved = ending.copy(id = ChapterId("https://media.test/new.mp3"))
      checkUndo(
        files = listOf(moved),
        expected = BookPosition(moved.id, 35_000),
        original = BookPosition(ending.id, 35_000),
        bookId = BookId("podcast://series/river-test"),
      ) { id, time ->
        if (id == ending.id) BookPosition(moved.id, time) else null
      }
    }

  @Test
  fun `undo restores a bookmark when one file replaces both files`() = runTest {
    val whole = chapter().copy(id = ChapterId("whole"), duration = 90_000)
    checkUndo(listOf(whole), BookPosition(whole.id, 75_000))
  }

  @Test
  fun `undo keeps the book time when only file lengths change`() = runTest {
    val files = listOf(opening.copy(duration = 20_000), ending.copy(duration = 70_000))
    checkUndo(files, BookPosition(ending.id, 55_000))
  }

  @Test
  fun `undo keeps the original file at a boundary when the files stay the same`() = runTest {
    val end = BookPosition(opening.id, opening.duration)
    checkUndo(listOf(opening, ending), expected = end, original = end)
  }

  @Test
  fun `undo preserves the time beyond a temporary shorter edition`() = runTest {
    checkUndo(listOf(opening), BookPosition(opening.id, 75_000))
  }

  private suspend fun checkUndo(
    files: List<Chapter>,
    expected: BookPosition,
    original: BookPosition = BookPosition(ending.id, 45_000),
    bookId: BookId = BookId("abs://item/owner/item"),
    remap: (ChapterId, Long) -> BookPosition? = { _, _ -> error("The bookmark was deleted") },
  ) {
    val before =
      content(name = "Opening", author = "Author")
        .copy(id = bookId, chapters = listOf(opening.id, ending.id))
    chapterRepo.put(listOf(opening, ending))
    contentRepo.put(before)
    val note =
      Bookmark(
        before.id,
        original.chapterId,
        "Signal",
        original.positionInChapter,
        before.addedAt,
        Bookmark.Id.random(),
      )
    db.bookmarkDao().addBookmark(note)
    val deleted = checkNotNull(notes.deleteBookmark(note.id))

    val changes = FileChangeRepoImpl(db, contentRepo, chapterRepo)
    assertTrue(
      changes.replace(before, files, remap) {
        it.copy(chapters = files.map { file -> file.id }, currentChapter = files.first().id)
      },
    )

    notes.restoreBookmark(deleted)
    assertEquals(
      note.copy(chapterId = expected.chapterId, time = expected.positionInChapter),
      notes.bookmarks(repo.get(before.id)!!.content).single(),
    )
  }

  @Test
  fun `new files keep the latest place and move bookmarks and both ends of a jump`() = runTest {
    val before = content(name = "Dune", author = "Herbert")
    val next = chapter().copy(id = ChapterId("new"))
    val files = FileChangeRepoImpl(db, contentRepo, chapterRepo)
    chapterRepo.put(chapter())
    contentRepo.put(
      before.copy(status = BookCategory.CURRENT, positionInChapter = 200, playbackSpeed = 1.5F),
    )
    val note =
      Bookmark(before.id, before.currentChapter, "Note", 400, before.addedAt, Bookmark.Id.random())
    val other = note.copy(bookId = BookId("other"), id = Bookmark.Id.random())
    db.bookmarkDao().addBookmark(note)
    db.bookmarkDao().addBookmark(other)
    val jump =
      ListeningEvent(
        bookId = before.id,
        type = ListeningEvent.Type.Seek,
        source = ListeningEvent.Source.App,
        atMillis = 100,
        chapterId = before.currentChapter,
        time = 300,
        toChapterId = before.currentChapter,
        toTime = 500,
      )
    db.listeningEventDao().insert(jump)
    val saved = db.listeningEventDao().events(before.id).first().single()

    val changed =
      files.replace(before, listOf(next), { _, time -> BookPosition(next.id, time + 10) }) {
        it.copy(
          chapters = listOf(next.id),
          currentChapter = next.id,
          positionInChapter = it.positionInChapter + 10,
        )
      }

    assertTrue(changed)
    assertEquals(210, repo.get(before.id)!!.position)
    assertEquals(1.5F, db.bookContentDao().all().single().playbackSpeed)
    assertEquals(note.copy(chapterId = next.id, time = 410), db.bookmarkDao().get(note.id))
    assertEquals(other, db.bookmarkDao().get(other.id))
    assertEquals(
      saved.copy(chapterId = next.id, time = 310, toChapterId = next.id, toTime = 510),
      db.listeningEventDao().events(before.id).first().single(),
    )
    assertFalse(files.replace(before, listOf(chapter()), { _, _ -> null }) { before })
    assertEquals(next, repo.get(before.id)!!.currentChapter)
  }

  @Test
  fun `a failed file change leaves the old lengths and place ready for another attempt`() =
    runTest {
      val before = content(name = "Dune", author = "Herbert")
      val files = FileChangeRepoImpl(db, contentRepo, chapterRepo)
      chapterRepo.put(chapter())
      contentRepo.put(before)
      val note =
        Bookmark(
          before.id,
          before.currentChapter,
          "Note",
          400,
          before.addedAt,
          Bookmark.Id.random(),
        )
      db.bookmarkDao().addBookmark(note)

      assertFailsWith<IllegalStateException> {
        files.replace(before, listOf(chapter().copy(duration = 900)), { _, _ -> error("cancel") }) {
          it.copy(positionInChapter = 200)
        }
      }

      assertEquals(chapter(), db.chapterDao().chapter(before.currentChapter))
      assertEquals(chapter(), chapterRepo.get(before.currentChapter))
      assertEquals(before, db.bookContentDao().all().single())
      assertEquals(before, contentRepo.get(before.id))
    }

  @Test
  fun `a stored media id cannot reopen a server book after sign out`() = runTest {
    val book =
      content(name = "Dune", author = "Herbert")
        .copy(
          id = BookId("abs://item/owner/item"),
          status = BookCategory.CURRENT,
          positionInChapter = 500,
        )
    chapterRepo.put(chapter())
    contentRepo.put(book)
    assertEquals(500, repo.get(book.id)?.position)

    repo.updateBook(book.id) { it.copy(isActive = false) }

    assertNull(repo.get(book.id))
    assertNull(repo.flow(book.id).first())
    repo.updateBook(book.id) { it.copy(isActive = true) }
    assertEquals(500, repo.get(book.id)?.position)
  }

  @Test
  fun `the final save can finish before the previous caller resumes`() = runTest {
    val book = content(name = "Dune", author = "Herbert")
    contentRepo.put(book)
    val started = CompletableDeferred<Unit>()
    val write =
      launch(start = CoroutineStart.UNDISPATCHED) {
        repo.updateBook(book.id) {
          started.complete(Unit)
          it.copy(positionInChapter = 5)
        }
      }

    runBlocking {
      withTimeout(5.seconds) {
        started.await()
        repo.updateBook(book.id) { it.copy(positionInChapter = 6) }
      }
    }
    write.join()
    assertEquals(6, db.bookContentDao().all().single().positionInChapter)
  }

  @Test
  fun `a folder scan can hide a book while playback saves its position`() = runTest {
    val book = content(name = "Dune", author = "Herbert")
    contentRepo.put(book)
    val writing = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    val dao =
      mockk<BookContentDao> {
        coEvery { all() } returns listOf(book)
        coEvery { insertAll(any()) } coAnswers
          {
            val contents = firstArg<List<BookContent>>()
            if (contents.single().isActive) {
              writing.complete(Unit)
              resume.await()
            }
            db.bookContentDao().insertAll(contents)
          }
      }
    val content = BookContentRepoImpl(dao)
    val books = BookRepositoryImpl(chapterRepo, content, customMetadataRepo)
    val save = launch { books.updateBook(book.id) { it.copy(positionInChapter = 500) } }
    writing.await()

    val scan =
      launch(start = CoroutineStart.UNDISPATCHED) { content.setAllInactiveExcept(emptyList()) }
    resume.complete(Unit)
    save.join()
    scan.join()

    val expected = book.copy(positionInChapter = 500, isActive = false)
    assertEquals(expected, content.get(book.id))
    assertEquals(expected, db.bookContentDao().all().single())
  }

  @Test
  fun `a name the files already have isn't kept, so the book follows its files`() = runTest {
    val content = content(name = "Dune", author = "Herbert")
    contentRepo.put(content)

    repo.updateCustomMetadata(content.id) { it.copy(name = "Dune", author = "Frank Herbert") }

    assertEquals(
      expected = CustomMetadata(content.id, author = "Frank Herbert"),
      actual = customMetadataRepo.get(content.id),
    )
  }

  @Test
  fun `a series the files already have isn't kept, so only the part is an edit`() = runTest {
    val content = content(name = "Dune", author = "Herbert", series = "Dune Chronicles", part = "1")
    contentRepo.put(content)

    repo.updateCustomMetadata(content.id) { it.copy(series = "Dune Chronicles", part = "2") }

    assertEquals(
      expected = CustomMetadata(content.id, part = "2"),
      actual = customMetadataRepo.get(content.id),
    )
  }

  @Test
  fun `a book that isn't in the library gets no edits`() = runTest {
    val id = BookId("dune")

    repo.updateCustomMetadata(id) { it.copy(name = "Dune Messiah") }

    assertEquals(expected = emptyList(), actual = db.customMetadataDao().all())
  }

  @Test
  fun `a book that didn't change isn't built again when another book plays`() = runTest {
    chapterRepo.put(chapter())
    val dune = content(name = "Dune", author = "Herbert")
    val emma = content(name = "Emma", author = "Austen")
    contentRepo.put(listOf(dune, emma))
    val before = repo.flow().first()

    repo.updateBook(emma.id) { it.copy(positionInChapter = 5) }

    val after = repo.flow().first()
    assertSame(
      expected = before.single { it.id == dune.id },
      actual = after.single { it.id == dune.id },
    )
    assertEquals(expected = 5, actual = after.single { it.id == emma.id }.content.positionInChapter)
  }

  @Test
  fun `a chapter that changed shows in its book`() = runTest {
    chapterRepo.put(chapter())
    val dune = content(name = "Dune", author = "Herbert")
    contentRepo.put(dune)
    repo.flow().first()

    chapterRepo.put(chapter().copy(duration = 2000))

    assertEquals(expected = 2000, actual = repo.flow().first().single().chapters.single().duration)
  }

  @Test
  fun `a finish survives a new duration and a fresh read from Room`() = runTest {
    val book = content(name = "Dune", author = "Herbert")
    chapterRepo.put(chapter())
    contentRepo.put(book)
    assertEquals(1000, repo.get(book.id)!!.duration)
    repo.updateBook(book.id) { it.copy(status = BookCategory.FINISHED) }

    chapterRepo.put(chapter().copy(duration = 2000))

    assertEquals(BookCategory.FINISHED, db.bookContentDao().all().single().status)
    assertEquals(2000L, repo.get(book.id)!!.duration)
    assertEquals(2000L, repo.get(book.id)!!.position)
  }

  @Test
  fun `a new name shows in its book`() = runTest {
    chapterRepo.put(chapter())
    val dune = content(name = "Dune", author = "Herbert")
    contentRepo.put(dune)
    repo.flow().first()

    repo.updateCustomMetadata(dune.id) { it.copy(name = "Dune Messiah") }

    assertEquals(expected = "Dune Messiah", actual = repo.flow().first().single().name)
  }

  private fun chapter() =
    Chapter(
      id = ChapterId("chapter"),
      name = "chapter",
      duration = 1000,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      fileSize = 10,
      markData = emptyList(),
    )

  private fun content(
    name: String,
    author: String,
    series: String? = null,
    part: String? = null,
  ) =
    BookContent(
      id = BookId(name),
      playbackSpeed = 1F,
      skipSilence = false,
      isActive = true,
      lastPlayedAt = Instant.fromEpochMilliseconds(0),
      addedAt = Instant.fromEpochMilliseconds(0),
      chapters = listOf(ChapterId("chapter")),
      currentChapter = ChapterId("chapter"),
      positionInChapter = 0,
      status = BookCategory.NOT_STARTED,
      gain = 0F,
      metadata =
        BookMetadata(
          name = name,
          author = author,
          album = null,
          title = null,
          genre = null,
          narrator = null,
          series = series,
          part = part,
          cover = null,
          fileLastModified = null,
        ),
    )
}
