package voice.features.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import voice.core.data.BookCategory
import voice.core.data.ChapterId
import voice.core.data.MarkData
import voice.core.sleeptimer.ChapterTarget
import voice.core.sleeptimer.SleepTimerState

class WidgetModelsTest {

  private val now = Instant.parse("2026-10-08T22:00:00Z")

  @Test
  fun `chapter number counts the marks of earlier chapters`() {
    val marked =
      chapter(
        duration = 20.minutes.inWholeMilliseconds,
        marks =
          listOf(
            MarkData(0, "Loomings"),
            MarkData(10.minutes.inWholeMilliseconds, "The Carpet-Bag"),
          ),
      )
    val second = chapter(name = "The Spouter-Inn")
    val third = chapter(name = "The Counterpane")
    val book = book(chapters = listOf(marked, second, third), currentChapter = third.id)

    val nowPlaying = nowPlayingBook(book, playing = false, SleepTimerState.Disabled, now)

    assertEquals(4, nowPlaying.chapterNumber)
    assertEquals(4, nowPlaying.chapterCount)
    assertEquals("The Counterpane", nowPlaying.chapterName)
  }

  @Test
  fun `a book with a single chapter has no chapter name`() {
    val book = book(chapters = listOf(chapter(name = "Moby-Dick")))

    assertNull(nowPlayingBook(book, playing = false, SleepTimerState.Disabled, now).chapterName)
  }

  @Test
  fun `time left is at the playback speed and the position only counts in whole minutes`() {
    val first = chapter(duration = 30.minutes.inWholeMilliseconds)
    val second = chapter(duration = 30.minutes.inWholeMilliseconds)
    val book =
      book(
        chapters = listOf(first, second),
        currentChapter = second.id,
        positionInChapter = (10.minutes + 20.seconds).inWholeMilliseconds,
        speed = 2F,
      )

    val nowPlaying = nowPlayingBook(book, playing = true, SleepTimerState.Disabled, now)

    assertEquals(10.minutes, nowPlaying.remaining)
    assertEquals(40F / 60F, nowPlaying.progress)
    assertEquals(60.minutes, nowPlaying.duration)
  }

  @Test
  fun `time left rounds up to whole minutes`() {
    val single = chapter(duration = (2.minutes + 30.seconds).inWholeMilliseconds)
    val book = book(chapters = listOf(single))

    assertEquals(
      3.minutes,
      nowPlayingBook(book, playing = false, SleepTimerState.Disabled, now).remaining,
    )
  }

  @Test
  fun `the widget shows the saved status even in the last five seconds`() {
    val single = chapter(duration = (10.minutes + 3.seconds).inWholeMilliseconds)

    val almost =
      book(
        chapters = listOf(single),
        positionInChapter = single.duration - 4.seconds.inWholeMilliseconds,
      )
    val finished = almost.update { it.copy(status = BookCategory.FINISHED) }

    assertFalse(nowPlayingBook(almost, playing = false, SleepTimerState.Disabled, now).finished)
    val completed = nowPlayingBook(finished, playing = false, SleepTimerState.Disabled, now)
    assertTrue(completed.finished)
    assertEquals(1F, completed.progress)
    assertEquals(0.seconds, completed.remaining)
  }

  @Test
  fun `a timed sleep timer ends at a clock time rounded to the minute`() {
    val end =
      sleepTimerEnd(
        SleepTimerState.Enabled.WithDuration(20.minutes + 20.seconds),
        playing = true,
        book = null,
        now,
      )

    assertEquals(SleepTimerEnd.At(Instant.parse("2026-10-08T22:20:00Z")), end)
  }

  @Test
  fun `a paused timed sleep timer has the time left instead of a clock time`() {
    val end =
      sleepTimerEnd(
        SleepTimerState.Enabled.WithDuration(14.minutes + 20.seconds),
        playing = false,
        book = null,
        now,
      )

    assertEquals(SleepTimerEnd.After(15.minutes), end)
  }

  @Test
  fun `an end of chapter sleep timer ends with the chapter at the playback speed`() {
    val single = chapter(duration = 30.minutes.inWholeMilliseconds)
    val book =
      book(
        chapters = listOf(single),
        positionInChapter = 10.minutes.inWholeMilliseconds,
        speed = 2F,
      )

    val end = sleepTimerEnd(SleepTimerState.Enabled.WithEndOfChapter(), playing = true, book, now)

    assertEquals(SleepTimerEnd.At(Instant.parse("2026-10-08T22:10:00Z")), end)
  }

  @Test
  fun `an end of chapter sleep timer has no end time while paused or without a book`() {
    val book = book(chapters = listOf(chapter(duration = 30.minutes.inWholeMilliseconds)))

    assertEquals(
      SleepTimerEnd.EndOfChapter,
      sleepTimerEnd(SleepTimerState.Enabled.WithEndOfChapter(), playing = false, book, now),
    )
    assertEquals(
      SleepTimerEnd.EndOfChapter,
      sleepTimerEnd(SleepTimerState.Enabled.WithEndOfChapter(), playing = true, book = null, now),
    )
  }

  @Test
  fun `a chapter target ends the timer at the end of that chapter, at the playback speed`() {
    val first = chapter(duration = 30.minutes.inWholeMilliseconds)
    val second = chapter(duration = 30.minutes.inWholeMilliseconds)
    val book =
      book(
        chapters = listOf(first, second),
        positionInChapter = 10.minutes.inWholeMilliseconds,
        speed = 2F,
      )
    val target = ChapterTarget(second.id, 0)

    val end =
      sleepTimerEnd(
        SleepTimerState.Enabled.WithEndOfChapter(target),
        playing = true,
        book = book,
        now = now,
      )

    assertEquals(SleepTimerEnd.At(Instant.parse("2026-10-08T22:25:00Z")), end)
  }

  @Test
  fun `a chapter target the book does not hold shows the generic end`() {
    val book = book(chapters = listOf(chapter()))
    val target = ChapterTarget(ChapterId("missing"), 0)

    assertEquals(
      SleepTimerEnd.EndOfChapter,
      sleepTimerEnd(
        SleepTimerState.Enabled.WithEndOfChapter(target),
        playing = true,
        book = book,
        now = now,
      ),
    )
  }

  @Test
  fun `a chapter target behind the position shows the generic end`() {
    val first = chapter(duration = 30.minutes.inWholeMilliseconds)
    val second = chapter(duration = 30.minutes.inWholeMilliseconds)
    val book =
      book(
        chapters = listOf(first, second),
        currentChapter = second.id,
        positionInChapter = 10.minutes.inWholeMilliseconds,
      )
    val target = ChapterTarget(first.id, 0)

    assertEquals(
      SleepTimerEnd.EndOfChapter,
      sleepTimerEnd(
        SleepTimerState.Enabled.WithEndOfChapter(target),
        playing = true,
        book = book,
        now = now,
      ),
    )
  }

  @Test
  fun `the shelf shows started books, the current one first and then the most recently played`() {
    val started = book(positionInChapter = 1_000, lastPlayedAt = Instant.fromEpochSeconds(3))
    val recent = book(positionInChapter = 1_000, lastPlayedAt = Instant.fromEpochSeconds(5))
    val notStarted = book(lastPlayedAt = Instant.fromEpochSeconds(9))
    val single = chapter()
    val finished =
      book(
          chapters = listOf(single),
          positionInChapter = single.duration,
          lastPlayedAt = Instant.fromEpochSeconds(8),
        )
        .update { it.copy(status = BookCategory.FINISHED) }
    val current = book(lastPlayedAt = Instant.fromEpochSeconds(1))

    val shelf =
      shelfBooks(
        listOf(started, recent, notStarted, finished, current),
        currentBookId = current.id,
        playing = true,
      )

    assertEquals(listOf(current.id, recent.id, started.id), shelf.map { it.id })
    assertEquals(listOf(true, false, false), shelf.map { it.playing })
  }

  @Test
  fun `the shelf includes a book rewound to zero and excludes a manual finish`() {
    val started = book().update { it.copy(status = BookCategory.CURRENT) }
    val finished =
      book(positionInChapter = 5_000).update { it.copy(status = BookCategory.FINISHED) }
    val shelf = shelfBooks(listOf(started, finished), currentBookId = null, playing = false)
    assertEquals(listOf(started.id), shelf.map { it.id })
  }

  @Test
  fun `the shelf leaves out hidden books, even the current one`() {
    val started = book(positionInChapter = 1_000)
    val hidden = book(positionInChapter = 1_000, hidden = true)
    val current = book(hidden = true)

    val shelf =
      shelfBooks(listOf(started, hidden, current), currentBookId = current.id, playing = false)

    assertEquals(listOf(started.id), shelf.map { it.id })
  }

  @Test
  fun `the shelf holds at most five books`() {
    val books = List(8) { book(positionInChapter = 1_000) }

    assertEquals(SHELF_MAX_BOOKS, shelfBooks(books, currentBookId = null, playing = false).size)
  }

  @Test
  fun `the now playing layout follows the widget size`() {
    assertEquals(NowPlayingLayout.Cover, nowPlayingLayout(DpSize(80.dp, 80.dp)))
    assertEquals(NowPlayingLayout.Cover, nowPlayingLayout(DpSize(80.dp, 200.dp)))
    assertEquals(NowPlayingLayout.Bar, nowPlayingLayout(DpSize(180.dp, 90.dp)))
    assertEquals(NowPlayingLayout.Strip, nowPlayingLayout(DpSize(320.dp, 90.dp)))
    assertEquals(NowPlayingLayout.Art, nowPlayingLayout(DpSize(160.dp, 160.dp)))
    assertEquals(NowPlayingLayout.Hero, nowPlayingLayout(DpSize(320.dp, 180.dp)))
    assertEquals(NowPlayingLayout.HeroTall, nowPlayingLayout(DpSize(320.dp, 300.dp)))
  }

  @Test
  fun `as the strip gets narrower, it keeps play, then the cover, then the title, then rewind, then fast forward`() {
    val wide = stripSizes(DpSize(374.dp, 96.dp))!!
    assertTrue(wide.title)
    assertEquals(2, wide.skips)

    val narrow = stripSizes(DpSize(296.dp, 96.dp))!!
    assertTrue(narrow.title)
    assertEquals(1, narrow.skips)
    assertTrue(narrow.middleWidth >= 80.dp)

    val narrower = stripSizes(DpSize(220.dp, 96.dp))!!
    assertFalse(narrower.title)
    assertEquals(0, narrower.skips)

    assertNull(stripSizes(DpSize(150.dp, 96.dp)))
  }

  @Test
  fun `a larger font keeps more room for the title`() {
    assertEquals(1, stripSizes(DpSize(374.dp, 96.dp), fontScale = 2F)!!.skips)
  }
}
