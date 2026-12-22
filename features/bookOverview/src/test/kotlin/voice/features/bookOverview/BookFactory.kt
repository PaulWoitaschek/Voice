package voice.features.bookOverview

import kotlin.time.Instant
import kotlin.uuid.Uuid
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata

fun book(
  chapters: List<Chapter> = listOf(chapter(), chapter()),
  time: Long = 42,
  currentChapter: ChapterId = chapters.first().id,
  name: String = Uuid.random().toString(),
  author: String? = Uuid.random().toString(),
  narrator: String? = null,
  genre: String? = null,
  series: String? = null,
  part: String? = null,
  lastPlayedAt: Instant = Instant.fromEpochMilliseconds(0),
  id: BookId = BookId(Uuid.random().toString()),
  hidden: Boolean = false,
  status: BookCategory =
    when {
      time == 0L && currentChapter == chapters.first().id -> BookCategory.NOT_STARTED
      time == chapters.sumOf { it.duration } -> BookCategory.FINISHED
      else -> BookCategory.CURRENT
    },
): Book {
  return Book(
    content =
      BookContent(
        status = status,
        positionInChapter = time,
        playbackSpeed = 1F,
        addedAt = Instant.fromEpochMilliseconds(0),
        chapters = chapters.map { it.id },
        currentChapter = currentChapter,
        isActive = true,
        lastPlayedAt = lastPlayedAt,
        skipSilence = false,
        id = id,
        gain = 0F,
        metadata =
          BookMetadata(
            name = name,
            author = author,
            album = null,
            title = null,
            genre = genre,
            narrator = narrator,
            series = series,
            part = part,
            cover = null,
            fileLastModified = null,
          ),
      ),
    chapters = chapters,
    custom = CustomMetadata(id, hidden = hidden),
  )
}

fun chapter(
  duration: Long = 10000,
  id: ChapterId = ChapterId(Uuid.random().toString()),
): Chapter {
  return Chapter(
    id = id,
    name = Uuid.random().toString(),
    duration = duration,
    fileLastModified = Instant.fromEpochMilliseconds(0),
    markData = emptyList(),
    fileSize = 0,
  )
}
