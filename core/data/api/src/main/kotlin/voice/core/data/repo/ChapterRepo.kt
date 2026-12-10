package voice.core.data.repo

import kotlin.time.Instant
import voice.core.data.Chapter
import voice.core.data.ChapterId

public interface ChapterRepo {
  public suspend fun get(id: ChapterId): Chapter?

  public suspend fun get(ids: List<ChapterId>): List<Chapter>

  public suspend fun put(chapter: Chapter)

  public suspend fun put(chapters: List<Chapter>)
}

public suspend inline fun ChapterRepo.getOrPut(
  id: ChapterId,
  lastModified: Instant,
  fileSize: Long,
  scanVersion: Int,
  defaultValue: () -> Chapter?,
): Chapter? {
  val chapter = get(id)
  if (
    chapter != null &&
      chapter.fileLastModified == lastModified &&
      chapter.fileSize == fileSize &&
      chapter.scanVersion == scanVersion
  ) {
    return chapter
  }
  // guard: an unreadable file, like on an offline cloud, keeps its old chapter, and the next scan
  // tries again
  return defaultValue()?.also { put(it) } ?: chapter
}
