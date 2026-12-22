package voice.core.data

import kotlin.test.Test
import kotlin.test.assertEquals
import voice.core.data.repo.withFiles

class BookCategoryTest {

  @Test
  fun `a new book starts in the first file even after the scanner adds an earlier file`() {
    val book = book(time = 0)
    val ids = listOf(ChapterId("intro")) + book.content.chapters
    val scanned = book.content.withFiles(ids, book.content.metadata) { error("New book") }

    assertEquals(ReadingProgress.NotStarted, scanned.progress)
    assertEquals(ids.first(), scanned.currentChapter)
    assertEquals(0L, scanned.positionInChapter)
  }

  @Test
  fun `appending a file reopens a book heard to the end and preserves a manual finish`() {
    val book = book()
    val last = book.chapters.last()
    val end = BookPosition(last.id, last.duration)
    val heard = book.content.withProgress(ReadingProgress.Finished(end))
    val manual = heard.copy(markedCompletedAt = heard.lastPlayedAt)
    val imported = heard.copy(positionInChapter = last.duration / 2)
    val extra = ChapterId("extra")
    val appended = heard.chapters + extra

    assertEquals(
      ReadingProgress.InProgress(end),
      heard.withFiles(appended, heard.metadata) { last.duration }.progress,
    )
    assertEquals(
      ReadingProgress.InProgress(end),
      heard.withFiles(appended, heard.metadata) { last.duration + 8 }.progress,
    )
    assertEquals(
      manual.progress,
      manual.withFiles(appended, manual.metadata) { last.duration }.progress,
    )
    assertEquals(
      imported.progress,
      imported.withFiles(appended, imported.metadata) { last.duration }.progress,
    )
    assertEquals(
      heard.progress,
      heard.withFiles(listOf(extra) + heard.chapters, heard.metadata) { last.duration }.progress,
    )
  }

  @Test
  fun `current and finished books can both be at the start`() {
    val book = book(time = 0)
    val start = BookPosition(book.chapters.first().id, 0)
    val current = book.update { it.withProgress(ReadingProgress.InProgress(start)) }
    val finished = current.update { it.withProgress(ReadingProgress.Finished(start)) }

    assertEquals(BookCategory.NOT_STARTED, book.category)
    assertEquals(BookCategory.CURRENT, current.category)
    assertEquals(ReadingProgress.InProgress(start), current.content.progress)
    assertEquals(BookCategory.FINISHED, finished.category)
    assertEquals(ReadingProgress.Finished(start), finished.content.progress)
  }

  @Test
  fun `a reset clears the position in another file`() {
    val book = book()
    val finished =
      book.content.withProgress(ReadingProgress.Finished(BookPosition(book.chapters.last().id, 42)))

    val reset = finished.withProgress(ReadingProgress.NotStarted)

    assertEquals(ReadingProgress.NotStarted, reset.progress)
    assertEquals(book.chapters.first().id, reset.currentChapter)
    assertEquals(0L, reset.positionInChapter)
  }

  @Test
  fun `only legacy data uses the last five seconds to infer a finish`() {
    val book = book(chapters = listOf(chapter()), time = 9_000)
    val file = book.currentChapter.id

    assertEquals(BookCategory.CURRENT, book.category)
    assertEquals(BookCategory.NOT_STARTED, book.legacyCategory(file, 0))
    assertEquals(BookCategory.CURRENT, book.legacyCategory(file, 4_999))
    assertEquals(BookCategory.FINISHED, book.legacyCategory(file, 5_000))
  }

  @Test
  fun `a legacy series is current when a new episode has no duration yet`() {
    val id = audioSeriesId("island")
    val original = book(chapters = listOf(chapter(), chapter(duration = 0)), time = 10_000)
    val series =
      original.copy(
        content = original.content.copy(id = id),
        custom = original.custom.copy(bookId = id),
      )

    assertEquals(BookCategory.CURRENT, series.legacyCategory(series.currentChapter.id, 10_000))
    assertEquals(BookCategory.FINISHED, original.legacyCategory(original.currentChapter.id, 10_000))
  }
}
