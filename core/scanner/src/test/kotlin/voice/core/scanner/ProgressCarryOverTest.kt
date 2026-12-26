package voice.core.scanner

import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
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
import voice.core.data.repo.BookContentRepoImpl
import voice.core.data.repo.ChapterRepo
import voice.core.data.repo.ChapterRepoImpl
import voice.core.data.repo.CustomMetadataRepoImpl
import voice.core.data.repo.ScannedBookRepoImpl
import voice.core.data.repo.internals.AppDb
import voice.core.data.store.CurrentBookStore
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult

@RunWith(AndroidJUnit4::class)
class ProgressCarryOverTest {

  private val db =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDb::class.java)
      .allowMainThreadQueries()
      .build()
  private val contents = BookContentRepoImpl(db.bookContentDao())
  private val customs = CustomMetadataRepoImpl(db.customMetadataDao())
  private val currentBookStore = MemoryStore<BookId?>(null)
  private val progressCarryOver =
    ProgressCarryOver(
      ScannedBookRepoImpl(db, contents, customs, ChapterRepoImpl(db.chapterDao())),
      CurrentBookStore(currentBookStore.data, currentBookStore::updateData) { true },
      FileChangePlayback { _, save ->
        if (save()) FileChangeResult.Saved else FileChangeResult.Rejected
      },
    )

  @After
  fun close() {
    db.close()
  }

  private val chapters = mutableMapOf<ChapterId, Chapter>()
  private val chapterRepo =
    mockk<ChapterRepo> {
      coEvery { get(ids = any()) } answers
        {
          firstArg<List<ChapterId>>().mapNotNull { chapters[it] }
        }
    }

  @Test
  fun `a document has the same key in every folder it is opened through`() {
    val throughParent =
      documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book/1.mp3")
    val throughBook =
      documentUri(tree = "primary:Audiobooks/Book", document = "primary:Audiobooks/Book/1.mp3")
    val singleFile =
      "content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2FBook%2F1.mp3"

    assertEquals(expected = throughParent.documentKey(), actual = throughBook.documentKey())
    assertEquals(expected = throughParent.documentKey(), actual = singleFile.toUri().documentKey())
  }

  @Test
  fun `the active folder supplies the title and settings when playback times tie`() = runTest {
    fun through(tree: String): BookContent {
      val folder = "primary:Library/Author/Book"
      return bookContent(
        id = BookId(documentUri(tree, folder)),
        chapters = listOf(ChapterId(documentUri(tree, "$folder/1.mp3"))),
      )
    }
    val original = through("primary:Library/Author/Book")
    val parent = through("primary:Library/Author")
    val active =
      carryOver(parent, listOf(original)).copy(playbackSpeed = 1.6F, skipSilence = true, gain = 3F)
    customs.put(CustomMetadata(parent.id, name = "Mine"))
    val grandparent = through("primary:Library")

    val moved = carryOver(grandparent, listOf(contents.get(original.id)!!, active))

    assertEquals("Mine", customs.get(grandparent.id).name)
    assertEquals(1.6F, moved.playbackSpeed)
    assertEquals(true, moved.skipSilence)
    assertEquals(3F, moved.gain)
  }

  @Test
  fun `a book added through another folder keeps its progress, name and bookmarks`() = runTest {
    val oldChapters =
      listOf("1.mp3", "2.mp3").map {
        ChapterId(
          documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book/$it"),
        )
      }
    val old =
      bookContent(
          id =
            BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book")),
          chapters = oldChapters,
        )
        .copy(
          currentChapter = oldChapters[1],
          positionInChapter = 42,
          status = BookCategory.FINISHED,
          lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"),
        )
    customs.put(CustomMetadata(old.id, name = "Renamed", cover = File("cover.webp")))
    val bookmark =
      Bookmark(
        bookId = old.id,
        chapterId = oldChapters[1],
        title = "Twist",
        time = 7,
        addedAt = Instant.fromEpochMilliseconds(0),
        id = Bookmark.Id.random(),
      )
    db.bookmarkDao().addBookmark(bookmark)
    currentBookStore.updateData { old.id }

    val newChapters =
      listOf("1.mp3", "2.mp3").map {
        ChapterId(
          documentUri(tree = "primary:Audiobooks/Book", document = "primary:Audiobooks/Book/$it"),
        )
      }
    val new =
      bookContent(
        id =
          BookId(
            documentUri(tree = "primary:Audiobooks/Book", document = "primary:Audiobooks/Book"),
          ),
        chapters = newChapters,
      )

    val carried = carryOver(new, previous = listOf(old))

    assertEquals(
      expected =
        new.copy(
          currentChapter = newChapters[1],
          positionInChapter = 0,
          status = BookCategory.FINISHED,
          lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"),
        ),
      actual = carried,
    )
    assertEquals(
      expected = CustomMetadata(new.id, name = "Renamed", cover = File("cover.webp")),
      actual = customs.get(new.id),
    )
    assertEquals(
      listOf(bookmark.copy(bookId = new.id, chapterId = newChapters[1])),
      db.bookmarkDao().all(),
    )
    assertEquals(expected = new.id, actual = currentBookStore.data.first())
  }

  @Test
  fun `a book added through another folder keeps its listening history`() = runTest {
    val oldChapters =
      listOf("1.mp3", "2.mp3").map {
        ChapterId(
          documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book/$it"),
        )
      }
    val old =
      bookContent(
        id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book")),
        chapters = oldChapters,
      )

    val newChapters =
      listOf("1.mp3", "2.mp3").map {
        ChapterId(
          documentUri(tree = "primary:Audiobooks/Book", document = "primary:Audiobooks/Book/$it"),
        )
      }
    val new =
      bookContent(
        id =
          BookId(
            documentUri(tree = "primary:Audiobooks/Book", document = "primary:Audiobooks/Book"),
          ),
        chapters = newChapters,
      )

    event(old, oldChapters[0])
    val _ = carryOver(new, previous = listOf(old))

    val moved = db.listeningEventDao().events(new.id).first().single()
    assertEquals(newChapters[0], moved.chapterId)
    assertEquals(newChapters[1], moved.toChapterId)
  }

  @Test
  fun `a book added through another folder keeps its listening sessions`() = runTest {
    val oldChapters =
      listOf("1.mp3", "2.mp3").map {
        ChapterId(
          documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book/$it"),
        )
      }
    val old =
      bookContent(
        id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book")),
        chapters = oldChapters,
      )

    val newChapters =
      listOf("1.mp3", "2.mp3").map {
        ChapterId(
          documentUri(tree = "primary:Audiobooks/Book", document = "primary:Audiobooks/Book/$it"),
        )
      }
    val new =
      bookContent(
        id =
          BookId(
            documentUri(tree = "primary:Audiobooks/Book", document = "primary:Audiobooks/Book"),
          ),
        chapters = newChapters,
      )

    session(old)
    val _ = carryOver(new, previous = listOf(old))

    assertEquals(new.id, db.listeningSessionDao().all().first().single().bookId)
  }

  @Test
  fun `a book split out of a bigger one takes the listening history of its chapters`() = runTest {
    val chapters =
      listOf("Book/1.mp3", "Other/1.mp3").map {
        ChapterId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/$it"))
      }
    val old =
      bookContent(
        id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks")),
        chapters = chapters,
      )
    val new =
      bookContent(
        id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book")),
        chapters = chapters.take(1),
      )

    chapters.forEach { event(old, it) }
    val _ = carryOver(new, previous = listOf(old))

    assertEquals(chapters[0], db.listeningEventDao().events(new.id).first().single().chapterId)
    assertEquals(chapters[1], db.listeningEventDao().events(old.id).first().single().chapterId)
  }

  @Test
  fun `a book split out of a bigger one keeps the name from its files`() = runTest {
    val chapters =
      listOf("Book/1.mp3", "Other/1.mp3").map {
        ChapterId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/$it"))
      }
    val old =
      bookContent(
          id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks")),
          chapters = chapters,
        )
        .copy(lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"))
    customs.put(CustomMetadata(old.id, name = "Everything"))
    val new =
      bookContent(
        id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book")),
        chapters = chapters.take(1),
      )

    val carried = carryOver(new, previous = listOf(old))

    assertEquals(expected = new.copy(lastPlayedAt = old.lastPlayedAt), actual = carried)
    assertEquals(CustomMetadata(new.id), customs.get(new.id))
  }

  @Test
  fun `the current book moves into a merged book even when another book was played later`() =
    runTest {
      val chapters =
        listOf("Dune/1.mp3", "Hyperion/1.mp3").map {
          ChapterId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/$it"))
        }
      val dune =
        bookContent(
            id =
              BookId(
                documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Dune"),
              ),
            chapters = chapters.take(1),
          )
          .copy(status = BookCategory.CURRENT, lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"))
      val hyperion =
        bookContent(
            id =
              BookId(
                documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Hyperion"),
              ),
            chapters = chapters.drop(1),
          )
          .copy(status = BookCategory.CURRENT, lastPlayedAt = Instant.parse("2026-01-02T10:00:00Z"))
      currentBookStore.updateData { dune.id }
      val merged =
        bookContent(
          id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks")),
          chapters = chapters,
        )

      val carried = carryOver(merged, previous = listOf(dune, hyperion))

      assertEquals(BookCategory.CURRENT, carried.status)
      assertEquals(expected = chapters[1], actual = carried.currentChapter)
      assertEquals(expected = merged.id, actual = currentBookStore.data.first())
    }

  @Test
  fun `switching back to a mode moves the current book back`() = runTest {
    val chapter =
      ChapterId(
        documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Dune/1.mp3"),
      )
    val lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z")
    val merged =
      bookContent(
          id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks")),
          chapters = listOf(chapter),
        )
        .copy(lastPlayedAt = lastPlayedAt)
    currentBookStore.updateData { merged.id }
    val dune =
      bookContent(
          id =
            BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Dune")),
          chapters = listOf(chapter),
        )
        .copy(lastPlayedAt = lastPlayedAt)

    val carried = carryOver(dune, previous = listOf(merged))

    assertEquals(expected = dune, actual = carried)
    assertEquals(expected = dune.id, actual = currentBookStore.data.first())
  }

  @Test
  fun `a book with marks and nights, rename its folder, the marks and nights stay with the book`() =
    runTest {
      val oldChapters = listOf("1.mp3", "2.mp3").map { file("primary:Audiobooks/Book/$it") }
      val markedAt = Instant.parse("2026-01-01T10:00:00Z")
      val old =
        bookContent(
            id =
              BookId(
                documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book"),
              ),
            chapters = oldChapters,
          )
          .copy(
            currentChapter = oldChapters[1],
            status = BookCategory.FINISHED,
            lastPlayedAt = markedAt,
            markedCompletedAt = markedAt,
            startedBeforeMark = true,
          )
      val newChapters = listOf("1.mp3", "2.mp3").map { file("primary:Audiobooks/Book (2020)/$it") }
      val new =
        bookContent(
          id =
            BookId(
              documentUri(
                tree = "primary:Audiobooks",
                document = "primary:Audiobooks/Book (2020)",
              ),
            ),
          chapters = newChapters,
        )

      session(old)
      val carried = carryOver(new, previous = listOf(old))

      assertEquals(expected = markedAt, actual = carried.markedCompletedAt)
      assertEquals(expected = true, actual = carried.startedBeforeMark)
      assertEquals(new.id, db.listeningSessionDao().all().first().single().bookId)
    }

  @Test
  fun `a book whose folder was renamed keeps its progress, name and bookmarks`() = runTest {
    val oldChapters = listOf("1.mp3", "2.mp3").map { file("primary:Audiobooks/Book/$it") }
    val old =
      bookContent(
          id =
            BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book")),
          chapters = oldChapters,
        )
        .copy(
          currentChapter = oldChapters[1],
          positionInChapter = 42,
          status = BookCategory.CURRENT,
          lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"),
        )
    customs.put(CustomMetadata(old.id, name = "Renamed", cover = File("cover.webp")))
    val bookmark =
      Bookmark(
        bookId = old.id,
        chapterId = oldChapters[1],
        title = "Twist",
        time = 7,
        addedAt = Instant.fromEpochMilliseconds(0),
        id = Bookmark.Id.random(),
      )
    db.bookmarkDao().addBookmark(bookmark)
    currentBookStore.updateData { old.id }

    val newChapters = listOf("1.mp3", "2.mp3").map { file("primary:Audiobooks/Book (2020)/$it") }
    val new =
      bookContent(
        id =
          BookId(
            documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book (2020)"),
          ),
        chapters = newChapters,
      )

    event(old, oldChapters[0])
    val carried = carryOver(new, previous = listOf(old))

    assertEquals(
      expected =
        new.copy(
          currentChapter = newChapters[1],
          positionInChapter = 42,
          status = BookCategory.CURRENT,
          lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"),
        ),
      actual = carried,
    )
    assertEquals(
      expected = CustomMetadata(new.id, name = "Renamed", cover = File("cover.webp")),
      actual = customs.get(new.id),
    )
    assertEquals(
      listOf(bookmark.copy(bookId = new.id, chapterId = newChapters[1])),
      db.bookmarkDao().all(),
    )
    val moved = db.listeningEventDao().events(new.id).first().single()
    assertEquals(newChapters[0], moved.chapterId)
    assertEquals(newChapters[1], moved.toChapterId)
    assertEquals(expected = new.id, actual = currentBookStore.data.first())
  }

  @Test
  fun `a moved book that was never played keeps what the listener changed and takes its names from its files`() =
    runTest {
      val old =
        bookContent(
            id =
              BookId(
                documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book"),
              ),
            chapters = listOf(file("primary:Audiobooks/Book/1.mp3")),
          )
          .copy(
            addedAt = Instant.parse("2025-01-01T10:00:00Z"),
          )
      customs.put(
        CustomMetadata(old.id, name = "Renamed", author = "Edited", cover = File("picked.webp")),
      )
      val oldWithCoverFromFiles = old.copy(metadata = old.metadata.copy(cover = File("found.webp")))
      val new =
        bookContent(
            id =
              BookId(
                documentUri(
                  tree = "primary:Audiobooks",
                  document = "primary:Audiobooks/Book (2020)",
                ),
              ),
            chapters = listOf(file("primary:Audiobooks/Book (2020)/1.mp3")),
          )
          .copy(metadata = old.metadata.copy(name = "Book (2020)"))

      val carried = carryOver(new, previous = listOf(oldWithCoverFromFiles))

      assertEquals(
        expected =
          new.copy(
            addedAt = old.addedAt,
            metadata = new.metadata.copy(cover = File("found.webp")),
          ),
        actual = carried,
      )
      assertEquals(
        expected =
          CustomMetadata(new.id, name = "Renamed", author = "Edited", cover = File("picked.webp")),
        actual = customs.get(new.id),
      )
    }

  @Test
  fun `a moved book follows the name from its files when the listener didn't give it one`() =
    runTest {
      val old =
        bookContent(
            id =
              BookId(
                documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book"),
              ),
            chapters = listOf(file("primary:Audiobooks/Book/1.mp3")),
          )
          .copy(lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"))
      val new =
        bookContent(
            id =
              BookId(
                documentUri(
                  tree = "primary:Audiobooks",
                  document = "primary:Audiobooks/Book (2020)",
                ),
              ),
            chapters = listOf(file("primary:Audiobooks/Book (2020)/1.mp3")),
          )
          .copy(metadata = old.metadata.copy(name = "Book (2020)"))

      val _ = carryOver(new, previous = listOf(old))

      assertEquals(expected = CustomMetadata(new.id), actual = customs.get(new.id))
    }

  @Test
  fun `a book that was in the library already keeps what the listener changed about it`() =
    runTest {
      val chapters = listOf("1.mp3", "2.mp3")
      val old =
        bookContent(
            id =
              BookId(
                documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book"),
              ),
            chapters =
              chapters.map {
                ChapterId(
                  documentUri(
                    tree = "primary:Audiobooks",
                    document = "primary:Audiobooks/Book/$it",
                  ),
                )
              },
          )
          .copy(lastPlayedAt = Instant.parse("2026-01-02T10:00:00Z"))
      val new =
        bookContent(
            id =
              BookId(
                documentUri(tree = "primary:Audiobooks/Book", document = "primary:Audiobooks/Book"),
              ),
            chapters =
              chapters.map {
                ChapterId(
                  documentUri(
                    tree = "primary:Audiobooks/Book",
                    document = "primary:Audiobooks/Book/$it",
                  ),
                )
              },
          )
          .copy(lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"))
      customs.put(CustomMetadata(old.id, name = "Theirs"))
      customs.put(CustomMetadata(new.id, name = "Mine"))

      val carried = carryOver(new, previous = listOf(old), inLibrary = true)

      assertEquals(expected = "Mine", actual = customs.get(new.id).name)
      assertEquals(expected = old.lastPlayedAt, actual = carried.lastPlayedAt)
    }

  @Test
  fun `a book that was in the library already doesn't take over a removed copy`() = runTest {
    val old =
      bookContent(
          id =
            BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book")),
          chapters = listOf(file("primary:Audiobooks/Book/1.mp3")),
        )
        .copy(
          positionInChapter = 42,
          status = BookCategory.CURRENT,
          lastPlayedAt = Instant.parse("2026-01-02T10:00:00Z"),
        )
    val copy =
      bookContent(
        id = BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Copy")),
        chapters = listOf(file("primary:Audiobooks/Copy/1.mp3")),
      )

    val carried = carryOver(copy, previous = listOf(old), inLibrary = true)

    assertEquals(expected = copy, actual = carried)
  }

  @Test
  fun `a book that only shares an intro with a removed book starts over`() = runTest {
    val oldIntro = file("primary:Audiobooks/Part 1/intro.mp3")
    val old =
      bookContent(
          id =
            BookId(
              documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Part 1"),
            ),
          chapters = listOf(oldIntro, file("primary:Audiobooks/Part 1/1.mp3", size = 20)),
        )
        .copy(
          currentChapter = oldIntro,
          positionInChapter = 42,
          status = BookCategory.CURRENT,
          lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"),
        )
    val new =
      bookContent(
        id =
          BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Part 2")),
        chapters =
          listOf(
            file("primary:Audiobooks/Part 2/intro.mp3"),
            file("primary:Audiobooks/Part 2/1.mp3", size = 30),
          ),
      )

    event(old, oldIntro)
    val carried = carryOver(new, previous = listOf(old))

    assertEquals(expected = new, actual = carried)
    assertEquals(emptyList(), db.listeningEventDao().events(new.id).first())
  }

  @Test
  fun `files with the same name keep their place in a moved book`() = runTest {
    fun chapters(folder: String) =
      listOf(
        file("primary:Audiobooks/$folder/CD1/01.mp3"),
        file("primary:Audiobooks/$folder/CD2/01.mp3"),
      )
    val oldChapters = chapters("Book")
    val old =
      bookContent(
          id =
            BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Book")),
          chapters = oldChapters,
        )
        .copy(
          currentChapter = oldChapters[1],
          positionInChapter = 42,
          status = BookCategory.CURRENT,
          lastPlayedAt = Instant.parse("2026-01-01T10:00:00Z"),
        )
    val newChapters = chapters("Moved")
    val new =
      bookContent(
        id =
          BookId(documentUri(tree = "primary:Audiobooks", document = "primary:Audiobooks/Moved")),
        chapters = newChapters,
      )

    val carried = carryOver(new, previous = listOf(old))

    assertEquals(expected = newChapters[1], actual = carried.currentChapter)
  }

  private suspend fun carryOver(
    content: BookContent,
    previous: List<BookContent>,
    inLibrary: Boolean = false,
  ): BookContent {
    val library = if (inLibrary) previous + content else previous
    contents.put(library)
    progressCarryOver.save(
      stored = content.takeIf { inLibrary },
      content = content,
      parseResult =
        ChapterParseResult(
          chapters = chapterRepo.get(content.chapters),
          firstChapterMetadata = null,
          replacements = emptyList(),
        ),
      previousBooks =
        PreviousBooks(
          library = library,
          scanned = setOf(content.id),
          chapterRepo = chapterRepo,
        ),
    )
    return contents.get(content.id)!!
  }

  private suspend fun event(book: BookContent, chapter: ChapterId) {
    db
      .listeningEventDao()
      .insert(
        ListeningEvent(
          bookId = book.id,
          type = ListeningEvent.Type.Seek,
          source = ListeningEvent.Source.App,
          atMillis = 1000,
          chapterId = chapter,
          time = 7,
          toChapterId = book.chapters.last(),
          toTime = 42,
        ),
      )
  }

  private suspend fun session(book: BookContent) {
    val _ =
      db
        .listeningSessionDao()
        .upsert(
          ListeningSession(book.id, 0, 1000, 1000, 1000, 0, false),
        )
  }

  private fun file(
    document: String,
    size: Long = 10,
  ): ChapterId {
    val id = ChapterId(documentUri(tree = "primary:Audiobooks", document = document))
    chapters[id] =
      Chapter(
        id = id,
        name = null,
        duration = 1000,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        fileSize = size,
        markData = emptyList(),
      )
    return id
  }

  private fun documentUri(
    tree: String,
    document: String,
  ) =
    DocumentsContract.buildDocumentUriUsingTree(
      DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", tree),
      document,
    )

  private fun bookContent(
    id: BookId,
    chapters: List<ChapterId>,
  ) =
    BookContent(
      id = id,
      playbackSpeed = 1F,
      skipSilence = false,
      isActive = true,
      lastPlayedAt = Instant.fromEpochMilliseconds(0),
      addedAt = Instant.parse("2026-02-01T10:00:00Z"),
      chapters = chapters,
      currentChapter = chapters.first(),
      positionInChapter = 0,
      status = BookCategory.NOT_STARTED,
      gain = 0F,
      metadata =
        BookMetadata(
          name = "Book",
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
}
