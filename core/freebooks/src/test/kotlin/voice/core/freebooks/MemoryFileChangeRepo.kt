package voice.core.freebooks

import voice.core.data.BookContent
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.ChapterRepo
import voice.core.data.repo.FileChangeRepo

internal class MemoryFileChangeRepo(
  private val contents: BookContentRepo,
  private val chapters: ChapterRepo,
) : FileChangeRepo {
  var bookmark: BookPosition? = null

  override suspend fun replace(
    previous: BookContent,
    files: List<Chapter>,
    remap: (ChapterId, Long) -> BookPosition?,
    update: (BookContent) -> BookContent?,
  ): Boolean {
    chapters.put(files)
    val current = contents.get(previous.id) ?: return false
    contents.put(update(current) ?: return false)
    bookmark = bookmark?.let { remap(it.chapterId, it.positionInChapter) ?: it }
    return true
  }
}
