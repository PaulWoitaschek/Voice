package voice.core.data.repo

import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.statusAfterRefresh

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
  val start = status == BookCategory.NOT_STARTED || currentChapter !in ids
  val sameFirstFile =
    chapters.first() == ids.first() && metadata.fileLastModified == scanned.fileLastModified
  return copy(
    chapters = ids,
    status =
      statusAfterRefresh(ids.size > chapters.size && ids.subList(0, chapters.size) == chapters),
    currentChapter = if (start) ids.first() else currentChapter,
    positionInChapter = if (start) 0 else positionInChapter,
    isActive = true,
    metadata =
      scanned.copy(
        cover = metadata.cover,
        noEmbeddedCover = metadata.noEmbeddedCover && sameFirstFile,
      ),
  )
}
