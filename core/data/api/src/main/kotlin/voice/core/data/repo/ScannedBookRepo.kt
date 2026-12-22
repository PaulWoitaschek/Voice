package voice.core.data.repo

import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ReadingProgress
import voice.core.data.progress
import voice.core.data.withProgress

public fun interface ScannedBookRepo {
  public suspend fun save(
    previous: BookContent?,
    scanned: BookContent,
    move: BookMove?,
    replacements: List<Chapter>,
  ): Set<BookId>?
}

public class BookMove(
  public val books: Map<BookId, List<ChapterId>>,
  public val chapters: Map<ChapterId, ChapterId>,
  public val sameBook: BookId?,
)

public fun BookContent.withFiles(ids: List<ChapterId>, scanned: BookMetadata): BookContent {
  val sameFirstFile =
    chapters.first() == ids.first() && metadata.fileLastModified == scanned.fileLastModified
  val next =
    when (val value = progress) {
      ReadingProgress.NotStarted -> value
      is ReadingProgress.InProgress ->
        if (value.position.chapterId in ids) value
        else ReadingProgress.InProgress(BookPosition(ids.first(), 0))
      ReadingProgress.Finished -> {
        val appended = ids.size > chapters.size && ids.subList(0, chapters.size) == chapters
        ReadingProgress.Finished.afterAppend(if (appended) ids[chapters.size] else null)
      }
    }
  return withProgress(next, ids)
    .copy(
      isActive = true,
      metadata =
        scanned.copy(
          cover = metadata.cover,
          noEmbeddedCover = metadata.noEmbeddedCover && sameFirstFile,
        ),
    )
}
