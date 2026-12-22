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

public inline fun BookContent.withFiles(
  ids: List<ChapterId>,
  scanned: BookMetadata,
  duration: (ChapterId) -> Long?,
): BookContent {
  val start = status == BookCategory.NOT_STARTED || currentChapter !in ids
  val sameFirstFile =
    chapters.first() == ids.first() && metadata.fileLastModified == scanned.fileLastModified
  val appendedAtEnd =
    status == BookCategory.FINISHED &&
      currentChapter == chapters.last() &&
      ids.size > chapters.size &&
      ids.subList(0, chapters.size) == chapters &&
      // platform: The scanner can estimate a longer duration than the decoder reports.
      duration(currentChapter)?.let { positionInChapter > 0 && it - positionInChapter <= 1_000 } ==
        true
  return copy(
    chapters = ids,
    status = statusAfterRefresh(appendedAtEnd),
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
