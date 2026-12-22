package voice.features.widget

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
import voice.core.data.MarkData

fun book(
  chapters: List<Chapter> = listOf(chapter(), chapter()),
  positionInChapter: Long = 0,
  currentChapter: ChapterId = chapters.first().id,
  speed: Float = 1F,
  lastPlayedAt: Instant = Instant.fromEpochMilliseconds(0),
  id: BookId = BookId(Uuid.random().toString()),
  hidden: Boolean = false,
): Book {
  return Book(
    content =
      BookContent(
        positionInChapter = positionInChapter,
        status =
          if (positionInChapter == 0L && currentChapter == chapters.first().id)
            BookCategory.NOT_STARTED
          else BookCategory.CURRENT,
        playbackSpeed = speed,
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
            name = "Moby-Dick",
            author = null,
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
    custom = CustomMetadata(id, hidden = hidden),
  )
}

fun chapter(
  duration: Long = 10_000,
  marks: List<MarkData> = emptyList(),
  name: String = "Chapter",
): Chapter {
  return Chapter(
    id = ChapterId(Uuid.random().toString()),
    name = name,
    duration = duration,
    fileLastModified = Instant.fromEpochMilliseconds(0),
    markData = marks,
    fileSize = 0,
  )
}
