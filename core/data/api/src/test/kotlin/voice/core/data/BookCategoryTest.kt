package voice.core.data

import kotlin.test.Test
import kotlin.test.assertEquals

class BookCategoryTest {

  @Test
  fun `a finished series is current when a new episode has no duration yet`() {
    val id = audioSeriesId("island")
    val original = book(chapters = listOf(chapter(), chapter(duration = 0)), time = 10_000)
    val series =
      original.copy(
        content = original.content.copy(id = id),
        custom = original.custom.copy(bookId = id),
      )

    assertEquals(BookCategory.CURRENT, series.category)
    assertEquals(BookCategory.FINISHED, original.category)
  }

  @Test
  fun finished() {
    val book =
      book().let { book ->
        val lastChapter = book.chapters.last()
        book.copy(
          content =
            book.content.copy(
              currentChapter = lastChapter.id,
              positionInChapter = lastChapter.duration,
            ),
        )
      }
    assertEquals(expected = BookCategory.FINISHED, actual = book.category)
  }

  @Test
  fun notStarted() {
    val book =
      book().let { book ->
        val firstChapter = book.chapters.first()
        book.copy(
          content =
            book.content.copy(
              currentChapter = firstChapter.id,
              positionInChapter = 0,
            ),
        )
      }
    assertEquals(expected = BookCategory.NOT_STARTED, actual = book.category)
  }

  @Test
  fun current() {
    val book =
      book().let { book ->
        book.copy(
          content =
            book.content.copy(
              currentChapter = book.chapters.last().id,
              positionInChapter = 0,
            ),
        )
      }
    assertEquals(expected = BookCategory.CURRENT, actual = book.category)
  }
}
