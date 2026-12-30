package voice.features.bookmark

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.toKotlinInstant
import kotlin.uuid.Uuid
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Bookmark
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.ListeningEvent
import voice.core.data.MarkData
import voice.core.ui.formatTime

internal val testZone: ZoneId = ZoneId.of("Europe/Berlin")

internal fun today(
  hour: Int,
  minute: Int = 0,
): Instant =
  ZonedDateTime.of(2026, 10, 7, hour, minute, 0, 0, testZone).toInstant().toKotlinInstant()

internal fun yesterday(
  hour: Int,
  minute: Int = 0,
): Instant =
  ZonedDateTime.of(2026, 10, 6, hour, minute, 0, 0, testZone).toInstant().toKotlinInstant()

internal fun testChapter(
  duration: Duration = 10.minutes,
  name: String? = null,
  marks: List<Pair<Duration, String>> = emptyList(),
): Chapter =
  Chapter(
    id = ChapterId("http://${Uuid.random()}"),
    name = name,
    duration = duration.inWholeMilliseconds,
    fileLastModified = Instant.fromEpochMilliseconds(0),
    fileSize = 0,
    markData =
      marks.map { (start, markName) ->
        MarkData(startMs = start.inWholeMilliseconds, name = markName)
      },
  )

internal fun testBook(
  chapters: List<Chapter>,
  currentChapter: ChapterId = chapters.first().id,
  positionInChapter: Duration = Duration.ZERO,
  id: BookId = BookId("echoes"),
): Book =
  Book(
    content =
      BookContent(
        positionInChapter = positionInChapter.inWholeMilliseconds,
        status =
          if (positionInChapter == Duration.ZERO && currentChapter == chapters.first().id)
            BookCategory.NOT_STARTED
          else BookCategory.CURRENT,
        playbackSpeed = 1F,
        addedAt = Instant.fromEpochMilliseconds(0),
        chapters = chapters.map { it.id },
        currentChapter = currentChapter,
        isActive = true,
        lastPlayedAt = Instant.fromEpochMilliseconds(0),
        skipSilence = false,
        id = id,
        gain = 0F,
        metadata =
          BookMetadata(
            name = "Echoes of Tomorrow",
            author = "Daniel Hartwell",
            album = null,
            title = null,
            genre = null,
            narrator = null,
            series = null,
            part = null,
            cover = null,
            fileLastModified = null,
          ),
      ),
    chapters = chapters,
    custom = CustomMetadata(id),
  )

internal fun testBookmark(
  chapter: Chapter,
  time: Duration,
  addedAt: Instant = today(9),
  title: String? = null,
  kind: Bookmark.Kind = Bookmark.Kind.Note,
  bookId: BookId = BookId("echoes"),
): Bookmark =
  Bookmark(
    bookId = bookId,
    chapterId = chapter.id,
    title = title,
    time = time.inWholeMilliseconds,
    addedAt = addedAt,
    id = Bookmark.Id(Uuid.random()),
    kind = kind,
  )

private var nextEventId = 1L

internal fun testEvent(
  type: ListeningEvent.Type,
  at: Instant,
  chapter: Chapter,
  time: Duration,
  source: ListeningEvent.Source = ListeningEvent.Source.App,
  to: Pair<Chapter, Duration>? = null,
): ListeningEvent =
  ListeningEvent(
    bookId = BookId("echoes"),
    type = type,
    source = source,
    atMillis = at.toEpochMilliseconds(),
    chapterId = chapter.id,
    time = time.inWholeMilliseconds,
    toChapterId = to?.first?.id,
    toTime = to?.second?.inWholeMilliseconds,
    id = nextEventId++,
  )

/**
 * mirror: A chapter without marks has a single mark that ends a millisecond before the chapter
 * does, see [Chapter.chapterMarks].
 */
internal fun chapterTime(
  time: Duration,
  chapterDuration: Duration = 10.minutes,
): String = formatTime(time.inWholeMilliseconds, chapterDuration.inWholeMilliseconds - 1)
