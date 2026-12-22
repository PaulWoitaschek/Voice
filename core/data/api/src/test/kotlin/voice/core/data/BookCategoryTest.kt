package voice.core.data

import kotlin.test.Test
import kotlin.test.assertEquals
import voice.core.data.repo.withFiles

class BookCategoryTest {

  @Test
  fun `a new book starts in the first file even after the scanner adds an earlier file`() {
    val book = book(time = 0)
    val ids = listOf(ChapterId("intro")) + book.content.chapters
    val scanned = book.content.withFiles(ids, book.content.metadata)

    assertEquals(ReadingProgress.NotStarted, scanned.progress)
    assertEquals(ids.first(), scanned.currentChapter)
    assertEquals(0L, scanned.positionInChapter)
  }

  @Test
  fun `appended files reopen a completed book at the start of the first new file`() {
    val finished = book().content.withProgress(ReadingProgress.Finished)
    val next = ChapterId("extra")
    val appended = finished.chapters + next + ChapterId("outro")
    val expected = ReadingProgress.InProgress(BookPosition(next, 0))

    assertEquals(expected, finished.withFiles(appended, finished.metadata).progress)
    val manual = finished.copy(markedCompletedAt = finished.lastPlayedAt)
    assertEquals(expected, manual.withFiles(appended, manual.metadata).progress)
    val prepended = listOf(next) + finished.chapters
    assertEquals(
      ReadingProgress.Finished,
      finished.withFiles(prepended, finished.metadata).progress,
    )
  }

  @Test
  fun `only current books have a place even when it is zero`() {
    val book = book(time = 0)
    val start = BookPosition(book.chapters.first().id, 0)
    val current = book.update { it.withProgress(ReadingProgress.InProgress(start)) }
    val finished = current.update { it.withProgress(ReadingProgress.Finished) }

    assertEquals(ReadingProgress.NotStarted, book.content.progress)
    assertEquals(ReadingProgress.InProgress(start), current.content.progress)
    assertEquals(ReadingProgress.Finished, finished.content.progress)
    assertEquals(finished.duration, finished.position)
    assertEquals(finished.chapters.last(), finished.currentChapter)
    assertEquals(finished.currentChapter.duration, finished.positionInChapter)
    assertEquals(0L, finished.content.positionInChapter)
  }

  @Test
  fun `a completion from an earlier build ignores its old place`() {
    val finished = book(time = 42).update { it.copy(status = BookCategory.FINISHED) }
    assertEquals(finished.duration, finished.position)
    assertEquals(finished.chapters.last(), finished.currentChapter)
    assertEquals(ReadingProgress.Finished, finished.content.progress)
  }

  @Test
  fun `a reset clears the position in another file`() {
    val book = book()
    val reset =
      book.content.withProgress(ReadingProgress.Finished).withProgress(ReadingProgress.NotStarted)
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
