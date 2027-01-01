package voice.core.sleeptimer

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import voice.core.data.Book

/** product: The target chapter or mark can go missing, then no end time is left to show. */
fun SleepTimerState.Enabled.WithEndOfChapter.chapterTimerLeft(book: Book): Duration? {
  val leftMs = chapterTimerLeftMs(book) ?: return null
  if (leftMs <= 0L) return null
  return leftMs.milliseconds / book.content.playbackSpeed.coerceAtLeast(0.1F).toDouble()
}

private fun SleepTimerState.Enabled.WithEndOfChapter.chapterTimerLeftMs(book: Book): Long? {
  val target = chapter ?: return book.currentMark.endMs - book.positionInChapter
  val chapterIndex = book.chapters.indexOfFirst { it.id == target.chapterId }
  if (chapterIndex < 0) return null
  val mark =
    book.chapters[chapterIndex].chapterMarks.find { it.startMs == target.startMs } ?: return null
  return book.chapters.take(chapterIndex).sumOf { it.duration } + mark.endMs - book.position
}
