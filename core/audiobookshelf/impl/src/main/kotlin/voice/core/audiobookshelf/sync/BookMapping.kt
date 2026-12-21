package voice.core.audiobookshelf.sync

import kotlin.math.roundToLong
import kotlin.time.Instant
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.api.AbsChapter
import voice.core.audiobookshelf.api.AbsLibraryItem
import voice.core.audiobookshelf.api.AbsSeries
import voice.core.audiobookshelf.api.AbsTrack
import voice.core.audiobookshelf.bookId
import voice.core.audiobookshelf.chapterId
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookMetadata
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.MarkData

// format: the durations of the tracks and the chapters don't line up to the millisecond
private const val BOUNDARY_TOLERANCE_SECONDS = 0.5

// guard: null when the server couldn't read a file of the book, Voice can't play it then
internal fun AbsLibraryItem.chapters(account: Account): List<Chapter>? {
  val bookChapters = media.chapters.orEmpty().sortedBy { it.start }
  // compat: only the audio files carry the file id on every server, like the official app reads it
  val inoByPath = media.audioFiles.orEmpty().associate { it.metadata?.path to it.ino }
  return media.tracks
    .orEmpty()
    .sortedBy { it.index }
    .map { track ->
      val path = track.metadata?.path ?: return null
      val ino = inoByPath[path] ?: return null
      val duration = track.duration ?: return null
      val marks = track.marks(duration, bookChapters)
      Chapter(
        id = account.chapterId(itemId = id, trackIndex = track.index, ino = ino),
        name = marks.singleOrNull()?.name?.takeIf { it.isNotBlank() } ?: track.name(),
        duration = (duration * 1000).roundToLong().coerceAtLeast(1),
        // mirror: [LibrarySync.sync] compares it with updatedAt to find the changed items
        fileLastModified = Instant.fromEpochMilliseconds(updatedAt),
        fileSize = track.metadata.size,
        markData = marks,
      )
    }
}

private fun AbsTrack.marks(
  duration: Double,
  bookChapters: List<AbsChapter>,
): List<MarkData> {
  val trackStart = startOffset
  val trackEnd = startOffset + duration
  val running = bookChapters.lastOrNull { it.start <= trackStart + BOUNDARY_TOLERANCE_SECONDS }
  val startingInside = bookChapters.filter {
    it.start > trackStart + BOUNDARY_TOLERANCE_SECONDS &&
      it.start < trackEnd - BOUNDARY_TOLERANCE_SECONDS
  }
  return buildList {
    if (running != null) {
      add(MarkData(startMs = 0, name = running.title.orEmpty()))
    }
    startingInside.forEach { chapter ->
      add(
        MarkData(
          startMs = ((chapter.start - trackStart) * 1000).roundToLong(),
          name = chapter.title.orEmpty(),
        ),
      )
    }
  }
}

private fun AbsTrack.name(): String {
  val fileName = metadata?.filename ?: title ?: return "Track $index"
  return fileName.substringBeforeLast('.').ifEmpty { fileName }
}

internal fun AbsLibraryItem.toBookContent(
  account: Account,
  chapters: List<Chapter>,
  existing: BookContent?,
  previousChapters: List<Chapter> = emptyList(),
): BookContent {
  val chapterIds = chapters.map { it.id }
  val metadata = media.metadata
  val series = metadata.series?.shown(existing?.metadata?.series)
  val position =
    existing?.let { content ->
      previousChapters
        .positionInBook(content.currentChapter, content.positionInChapter)
        ?.let(chapters::positionAt)
        ?: BookPosition(content.currentChapter, content.positionInChapter).takeIf {
          it.chapterId in chapterIds
        }
    } ?: BookPosition(chapterIds.first(), 0L)
  return BookContent(
    id = account.bookId(id),
    playbackSpeed = existing?.playbackSpeed ?: 1F,
    skipSilence = existing?.skipSilence ?: false,
    isActive = true,
    lastPlayedAt = existing?.lastPlayedAt ?: Instant.fromEpochMilliseconds(0),
    addedAt = existing?.addedAt ?: Instant.fromEpochMilliseconds(addedAt),
    chapters = chapterIds,
    currentChapter = position.chapterId,
    positionInChapter =
      position.positionInChapter.coerceIn(
        0,
        chapters.first { it.id == position.chapterId }.duration,
      ),
    gain = existing?.gain ?: 0F,
    metadata =
      BookMetadata(
        name = metadata.title?.takeIf { it.isNotBlank() } ?: chapters.first().name ?: id,
        author = metadata.authorName?.takeIf { it.isNotBlank() },
        album = null,
        title = null,
        genre = metadata.genres.joinToString(", ").takeIf { it.isNotBlank() },
        narrator = metadata.narratorName?.takeIf { it.isNotBlank() },
        series =
          series?.name?.takeIf { it.isNotBlank() }
            ?: metadata.seriesName?.takeIf { it.isNotBlank() },
        part = series?.sequence?.takeIf { it.isNotBlank() },
        cover = existing?.metadata?.cover,
        fileLastModified = null,
      ),
    serverLibraryId = libraryId,
    markedCompletedAt = existing?.markedCompletedAt,
    startedBeforeMark = existing?.startedBeforeMark ?: false,
  )
}

// format: the server puts a series it just got last, so the one a listener gave the book stays
// while the server has it.
// The server matches series names ignoring case and keeps the spelling it had.
internal fun List<AbsSeries>.shown(current: String?): AbsSeries? {
  return firstOrNull { it.name.equals(current, ignoreCase = true) } ?: firstOrNull()
}

internal fun Book.positionAt(positionMs: Long): BookPosition = chapters.positionAt(positionMs)

private fun List<Chapter>.positionAt(positionMs: Long): BookPosition =
  entryAt(positionMs.coerceIn(0, sumOf { it.duration }))

// guard: a shorter edition can be temporary. Moving entries to its end loses their original time.
internal fun List<Chapter>.entryAt(positionMs: Long): BookPosition {
  var remaining = positionMs
  forEachIndexed { index, chapter ->
    if (remaining < chapter.duration || index == lastIndex) {
      return BookPosition(chapter.id, remaining)
    }
    remaining -= chapter.duration
  }
  error("A book always has chapters")
}

internal fun List<Chapter>.positionInBook(
  chapterId: ChapterId,
  positionInChapter: Long,
): Long? {
  if (none { it.id == chapterId }) return null
  return takeWhile { it.id != chapterId }.sumOf { it.duration } + positionInChapter
}

// format: the server's line, as it resets a finished book to its start when it's told the book
// isn't finished
internal const val FINISHED_REMAINING_MS = 10_000L

internal val Book.isFinished: Boolean
  get() = position > 0 && duration - position < FINISHED_REMAINING_MS
