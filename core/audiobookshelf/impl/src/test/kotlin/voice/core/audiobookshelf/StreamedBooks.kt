package voice.core.audiobookshelf

import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata

internal fun serverBook(itemId: String = "dune"): Book =
  streamedBook(id = "abs://item/$itemId", chapter = "abs://item/$itemId/track/1/ino")

internal fun freeBook(identifier: String = "emma"): Book =
  streamedBook(
    id = "librivox://item/$identifier",
    chapter = "https://archive.org/download/$identifier/1.mp3",
  )

private fun streamedBook(
  id: String,
  chapter: String,
): Book {
  val chapterId = ChapterId(chapter)
  return Book(
    content =
      BookContent(
        id = BookId(id),
        playbackSpeed = 1F,
        skipSilence = false,
        isActive = true,
        lastPlayedAt = Instant.fromEpochMilliseconds(0),
        addedAt = Instant.fromEpochMilliseconds(0),
        chapters = listOf(chapterId),
        currentChapter = chapterId,
        positionInChapter = 0,
        gain = 0F,
        metadata =
          BookMetadata(
            name = id,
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
    chapters =
      listOf(
        Chapter(
          id = chapterId,
          name = null,
          duration = 60_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          fileSize = 100,
          markData = emptyList(),
        ),
      ),
    custom = CustomMetadata(BookId(id)),
  )
}
