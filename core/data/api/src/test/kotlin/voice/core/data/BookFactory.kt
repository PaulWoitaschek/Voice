package voice.core.data

import kotlin.time.Instant
import kotlin.uuid.Uuid

fun book(
  name: String = Uuid.random().toString(),
  chapters: List<Chapter> = listOf(chapter(), chapter()),
  time: Long = 42,
  currentChapter: ChapterId = chapters.first().id,
  lastPlayedAtMillis: Long = 0,
  addedAtMillis: Long = 0,
  series: String? = null,
  part: String? = null,
  hidden: Boolean = false,
): Book {
  val id = BookId(Uuid.random().toString())
  return Book(
    content =
      BookContent(
        positionInChapter = time,
        status =
          if (time == 0L && currentChapter == chapters.first().id) BookCategory.NOT_STARTED
          else BookCategory.CURRENT,
        playbackSpeed = 1F,
        addedAt = Instant.fromEpochMilliseconds(addedAtMillis),
        chapters = chapters.map { it.id },
        currentChapter = currentChapter,
        isActive = true,
        lastPlayedAt = Instant.fromEpochMilliseconds(lastPlayedAtMillis),
        skipSilence = false,
        id = id,
        gain = 0F,
        metadata =
          BookMetadata(
            name = name,
            author = Uuid.random().toString(),
            album = null,
            title = null,
            genre = null,
            narrator = null,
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
