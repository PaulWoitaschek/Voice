package voice.core.playback.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent.Type
import voice.core.data.MarkData
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.historyJumpType
import voice.core.playback.session.search.book

class PlaybackItemsTest {

  @Test
  fun `a short jump from history across a chapter mark is a chapter change`() {
    val chapter = chapter(90_000, MarkData(0, "One"), MarkData(60_000, "Two"))
    val book = book(listOf(chapter))
    val target = book.playbackItems().last()
    val from = PlaybackPosition(book.id, chapter.id, 40_000)

    assertEquals(Type.ChapterChange, target.historyJumpType(from, 60_000))
    assertEquals(Type.ChapterChange, target.historyJumpType(from.copy(time = 30_001), 60_000))
    assertEquals(Type.Seek, target.historyJumpType(from.copy(time = 30_000), 60_000))
    assertEquals(Type.Seek, target.historyJumpType(from.copy(time = 80_000), 60_000))
    assertEquals(
      Type.Seek,
      target.historyJumpType(from.copy(chapterId = ChapterId("other")), 60_000),
    )
  }

  @Test
  fun `maps file chapter position to clipped playback item`() {
    val chapter =
      chapter(
        duration = 20_000,
        MarkData(startMs = 0, name = "Intro"),
        MarkData(startMs = 12_000, name = "Chapter 1"),
      )
    val book = book(listOf(chapter))

    val playbackItem =
      book.playbackItemForPosition(
        chapterId = chapter.id,
        positionInChapterMs = 15_000,
      )

    assertEquals(expected = 1, actual = playbackItem?.index)
    assertEquals(expected = 3_000, actual = playbackItem?.positionInMediaItem(15_000))
    assertEquals(expected = 15_000, actual = playbackItem?.mediaId?.positionInChapter(3_000))
  }

  @Test
  fun `maps chapter duration position to last playback item`() {
    val chapter =
      chapter(
        duration = 20_000,
        MarkData(startMs = 0, name = "Intro"),
        MarkData(startMs = 12_000, name = "Chapter 1"),
      )
    val book = book(listOf(chapter))

    val playbackItem =
      book.playbackItemForPosition(
        chapterId = chapter.id,
        positionInChapterMs = chapter.duration,
      )

    assertEquals(expected = 1, actual = playbackItem?.index)
    assertEquals(expected = 7_999, actual = playbackItem?.positionInMediaItem(chapter.duration))
  }

  @Test
  fun `indexes marks across file chapters`() {
    val firstChapter =
      chapter(
        duration = 20_000,
        MarkData(startMs = 0, name = "One"),
        MarkData(startMs = 5_000, name = "Two"),
      )
    val secondChapter =
      chapter(
        duration = 20_000,
        MarkData(startMs = 0, name = "Three"),
        MarkData(startMs = 7_000, name = "Four"),
      )
    val book = book(listOf(firstChapter, secondChapter))

    val playbackItem =
      book.playbackItemForPosition(
        chapterId = secondChapter.id,
        positionInChapterMs = 8_000,
      )

    assertEquals(expected = 3, actual = playbackItem?.index)
    assertEquals(expected = secondChapter.id, actual = playbackItem?.mediaId?.realChapterId)
    assertEquals(expected = 1_000, actual = playbackItem?.positionInMediaItem(8_000))
  }

  private fun chapter(
    duration: Long,
    vararg marks: MarkData,
  ): Chapter {
    return Chapter(
      id = ChapterId(Uuid.random().toString()),
      name = "chapter",
      duration = duration,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      markData = marks.toList(),
      fileSize = 0,
    )
  }
}
