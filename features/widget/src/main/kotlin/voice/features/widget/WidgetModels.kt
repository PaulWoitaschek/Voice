package voice.features.widget

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.category
import voice.core.data.displayName
import voice.core.sleeptimer.SleepTimerState
import voice.core.ui.ThemeColorScheme

internal data class WidgetTheme(
  val seed: Int?,
  val themeColorScheme: ThemeColorScheme,
)

internal data class WidgetColorSettings(
  val themeColorScheme: ThemeColorScheme,
  val coverColors: Boolean,
)

/** perf: The [key] identifies the cover, so its shaped versions can be cached. */
internal data class WidgetCover(
  val key: String,
  val bitmap: Bitmap,
)

internal data class NowPlayingModel(
  val book: NowPlayingBook?,
  val libraryEmpty: Boolean,
  val colorSettings: WidgetColorSettings,
)

internal sealed interface NowPlayingState {

  val theme: WidgetTheme

  data class Empty(
    val libraryEmpty: Boolean,
    override val theme: WidgetTheme,
  ) : NowPlayingState

  data class Current(
    val book: NowPlayingBook,
    val cover: WidgetCover,
    override val theme: WidgetTheme,
  ) : NowPlayingState
}

internal data class NowPlayingBook(
  val title: String,
  val cover: String?,
  val chapterName: String?,
  val chapterNumber: Int,
  val chapterCount: Int,
  val progress: Float,
  val remaining: Duration,
  val duration: Duration,
  val speed: Float,
  val playing: Boolean,
  val finished: Boolean,
  val sleepTimerEnd: SleepTimerEnd?,
)

/**
 * perf: When a running sleep timer stops playback, rounded to the minute as the widgets show
 * minutes.
 */
internal sealed interface SleepTimerEnd {

  data class At(val time: Instant) : SleepTimerEnd

  /** product: The countdown waits while playback is paused, so there is no clock time yet. */
  data class After(val duration: Duration) : SleepTimerEnd

  data object EndOfChapter : SleepTimerEnd
}

internal data class ShelfModel(
  val books: List<ShelfBook>,
  val colorSettings: WidgetColorSettings,
)

internal data class ShelfState(
  val books: List<ShelfItem>,
  val theme: WidgetTheme,
)

internal data class ShelfItem(
  val book: ShelfBook,
  val cover: WidgetCover,
)

internal data class ShelfBook(
  val id: BookId,
  val title: String,
  val cover: String?,
  val progress: Float,
  val playing: Boolean,
)

internal const val SHELF_MAX_BOOKS = 5

/**
 * perf: The position only counts in whole minutes, so a playing book changes the widget once a
 * minute and not with every position update.
 */
internal fun nowPlayingBook(
  book: Book,
  playing: Boolean,
  sleepTimer: SleepTimerState,
  now: Instant,
): NowPlayingBook {
  val chapterCount = book.chapters.sumOf { it.chapterMarks.count() }
  val chapterNumber =
    book.chapters.take(book.currentChapterIndex).sumOf { it.chapterMarks.count() } +
      book.currentChapter.chapterMarks.indexOf(book.currentMark) +
      1
  val speed = book.content.playbackSpeed
  val position =
    if (book.category == BookCategory.FINISHED) book.duration
    else book.position / MINUTE_MS * MINUTE_MS
  return NowPlayingBook(
    title = book.name,
    cover = book.coverUrl,
    chapterName = book.currentMark.displayName(chapterNumber, chapterCount),
    chapterNumber = chapterNumber.coerceAtLeast(1),
    chapterCount = chapterCount,
    progress = progress(position, book.duration),
    remaining =
      ((book.duration - position).coerceAtLeast(0).milliseconds / speed.atSpeed())
        .roundUpToMinutes(),
    duration = book.duration.milliseconds,
    speed = speed,
    playing = playing,
    finished = !playing && book.category == BookCategory.FINISHED,
    sleepTimerEnd = sleepTimerEnd(sleepTimer, playing, book, now),
  )
}

internal fun sleepTimerEnd(
  state: SleepTimerState,
  playing: Boolean,
  book: Book?,
  now: Instant,
): SleepTimerEnd? {
  return when (state) {
    SleepTimerState.Disabled -> null
    is SleepTimerState.Enabled.WithDuration ->
      if (playing) {
        SleepTimerEnd.At((now + state.leftDuration).roundToMinute())
      } else {
        SleepTimerEnd.After(state.leftDuration.roundUpToMinutes())
      }
    is SleepTimerState.Enabled.WithEndOfChapter ->
      if (playing && book != null) {
        val left = chapterTimerLeft(state, book)
        if (left != null && left > 0) {
          SleepTimerEnd.At(
            (now + left.milliseconds / book.content.playbackSpeed.atSpeed()).roundToMinute(),
          )
        } else {
          SleepTimerEnd.EndOfChapter
        }
      } else {
        SleepTimerEnd.EndOfChapter
      }
  }
}

private fun chapterTimerLeft(
  state: SleepTimerState.Enabled.WithEndOfChapter,
  book: Book,
): Long? {
  val target = state.chapter ?: return book.currentMark.endMs - book.positionInChapter
  val chapterIndex = book.chapters.indexOfFirst { it.id == target.chapterId }
  if (chapterIndex < 0) return null
  val mark =
    book.chapters[chapterIndex].chapterMarks.find { it.startMs == target.startMs } ?: return null
  return book.chapters.take(chapterIndex).sumOf { it.duration } + mark.endMs - book.position
}

/**
 * product: The current book is on the shelf even before it was started, as it's what plays next.
 */
internal fun shelfBooks(
  books: List<Book>,
  currentBookId: BookId?,
  playing: Boolean,
): List<ShelfBook> {
  return books
    .filter {
      !it.custom.hidden &&
        it.category != BookCategory.FINISHED &&
        (it.category == BookCategory.CURRENT || it.id == currentBookId)
    }
    .sortedWith(
      compareByDescending<Book> { it.id == currentBookId }
        .thenByDescending { it.content.lastPlayedAt },
    )
    .take(SHELF_MAX_BOOKS)
    .map { book ->
      ShelfBook(
        id = book.id,
        title = book.name,
        cover = book.coverUrl,
        progress = (progress(book.position, book.duration) * 100).roundToInt() / 100F,
        playing = playing && book.id == currentBookId,
      )
    }
}

private fun progress(
  position: Long,
  duration: Long,
): Float {
  return if (duration > 0) {
    (position.toFloat() / duration).coerceIn(0F, 1F)
  } else {
    0F
  }
}

private fun Float.atSpeed(): Double = coerceAtLeast(0.1F).toDouble()

private fun Duration.roundUpToMinutes(): Duration = ceil(this / 1.minutes).minutes

private fun Instant.roundToMinute(): Instant =
  Instant.fromEpochSeconds((epochSeconds + 30).floorDiv(60) * 60)

private const val MINUTE_MS = 60_000L
