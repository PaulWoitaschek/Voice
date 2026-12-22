package voice.core.foldersync

import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Bookmark
import voice.core.data.CustomMetadata
import voice.core.data.ReadingProgress
import voice.core.playback.RemotePosition

@RunWith(AndroidJUnit4::class)
class PositionsTest {

  @Test
  fun `only books in the folder are written`() {
    val inFolder = book(lastPlayedAt = 1)
    val otherFolder = book(tree = "primary:Other", lastPlayedAt = 1)
    val singleFileUri =
      DocumentsContract.buildDocumentUri(
        "com.android.externalstorage.documents",
        "primary:Book.m4b",
      )
    val singleFileId = BookId(singleFileUri.toString())
    val singleFile =
      book(lastPlayedAt = 1).let {
        Book(it.content.copy(id = singleFileId), it.chapters, CustomMetadata(singleFileId))
      }

    val books = listOf(inFolder, otherFolder, singleFile)

    assertEquals(expected = listOf(inFolder), actual = books.keyedIn(folder()).map { it.book })
    assertEquals(expected = emptyList(), actual = books.keyedIn(singleFileUri))
  }

  @Test
  fun `a newer position is taken over`() {
    val book = book(currentFile = 0, position = 5000, lastPlayedAt = 1000)

    assertEquals(
      expected =
        RemotePosition(
          book = book,
          progress = ReadingProgress.InProgress(BookPosition(book.chapters[1].id, 3000)),
          playedAt = Instant.fromEpochMilliseconds(2000),
        ),
      actual = book.positionFrom(place(file = 1, position = 3000, playedAt = 2000)),
    )
  }

  @Test
  fun `old and explicit finishes move to the end and a current book keeps its place`() {
    val book = book()
    val current = place(file = 1, position = 55_000)
    val text =
      """{"books":{"a":{"place":{"file":1,"position":55000,"playedAt":2000,"status":"Later"}}}}"""
    val unknown = parseSyncFile(text)!!.books.getValue("a").place!!

    val finished = place(file = 0, position = 12_000, status = BookCategory.FINISHED)
    val end = RemotePosition(book, ReadingProgress.Finished, Instant.fromEpochMilliseconds(2000))
    assertEquals(
      ReadingProgress.InProgress(BookPosition(book.chapters[1].id, 55_000)),
      book.positionFrom(current)?.progress,
    )
    assertEquals(end, book.positionFrom(current.copy(status = null)))
    assertEquals(end, book.positionFrom(unknown))
    assertEquals(end, book.positionFrom(finished))
    val done = book.update { it.copy(status = BookCategory.FINISHED) }
    assertNull(done.positionFrom(finished))
  }

  @Test
  fun `a reset at the same position changes the book status`() {
    val book = book().update { it.copy(status = BookCategory.CURRENT) }
    val start = place(file = 0, position = 0, status = BookCategory.NOT_STARTED)

    assertEquals(ReadingProgress.NotStarted, book.positionFrom(start)?.progress)
    assertEquals(ReadingProgress.NotStarted, book.positionFrom(start.copy(status = null))?.progress)
  }

  @Test
  fun `a reset that points into a book is ignored`() {
    assertNull(book().positionFrom(place(status = BookCategory.NOT_STARTED)))
  }

  @Test
  fun `a position that isn't newer stays`() {
    val book = book(currentFile = 0, position = 5000, lastPlayedAt = 1000)

    assertNull(book.positionFrom(place(file = 1, position = 3000, playedAt = 1000)))
    assertNull(book.positionFrom(place(file = 1, position = 3000, playedAt = 999)))
  }

  @Test
  fun `a newer time at the same place is not taken over`() {
    val book = book(currentFile = 1, position = 5000, lastPlayedAt = 1000)

    assertNull(book.positionFrom(place(file = 1, position = 6000, playedAt = 2000)))
  }

  @Test
  fun `a position past the end of its file stops at the end`() {
    val book = book(lastPlayedAt = 1000)

    assertEquals(
      ReadingProgress.InProgress(BookPosition(book.chapters[1].id, 60_000)),
      book.positionFrom(place(file = 1, position = 90_000, playedAt = 2000))?.progress,
    )
  }

  @Test
  fun `a file the book doesn't have is ignored`() {
    val book = book(lastPlayedAt = 1000)
    val missing = place(file = 2, position = 0, playedAt = 2000)

    assertNull(book.positionFrom(missing))
    assertNull(book.positionFrom(missing.copy(status = BookCategory.FINISHED)))
  }

  @Test
  fun `a file with unknown fields can be read, a broken one is skipped`() {
    val text =
      """{"books":{"a":{"place":{"file":1,"position":2,"speed":1.5,"playedAt":3},"narrator":{}}},"other":{}}"""
    val file =
      SyncFile(
        mapOf(
          "a" to SyncedBook(place = SyncedPlace(file = 1, position = 2, playedAt = 3)),
        ),
      )

    assertEquals(file, parseSyncFile(text))
    assertEquals(file, parseSyncFile(file.encode()))
    assertNull(parseSyncFile("""{"books":{"a":{"place":{"file":1"""))
    assertNull(parseSyncFile("garbage"))
  }

  @Test
  fun `rewriting an older entry keeps its place, name and bookmarks without sharing its speed`() {
    val legacy =
      """
      {"books":{"a":{
        "place":{"file":1,"position":2,"speed":1.5,"playedAt":3},
        "name":{"value":"Book","changedAt":4},
        "bookmarks":{"00000000-0000-0000-0000-000000000001":{"file":1,"time":2,"addedAt":3,"changedAt":4}}
      }}}
    """
    val file = parseSyncFile(legacy)!!

    assertEquals(
      Json.parseToJsonElement(legacy.replace("1.5", "0.0")),
      Json.parseToJsonElement(file.encode()),
    )
  }

  @Test
  fun `a bookmark kind this version doesn't know is read as a note`() {
    val id = "00000000-0000-0000-0000-000000000001"
    val text =
      """{"books":{"a":{"bookmarks":{"$id":{"file":1,"time":2,"kind":"Later","addedAt":3,"changedAt":4}}}}}"""

    assertEquals(
      expected =
        SyncedBookmark(file = 1, time = 2, kind = Bookmark.Kind.Note, addedAt = 3, changedAt = 4),
      actual = parseSyncFile(text)?.books?.get("a")?.bookmarks?.get(Uuid.parse(id)),
    )
  }
}
