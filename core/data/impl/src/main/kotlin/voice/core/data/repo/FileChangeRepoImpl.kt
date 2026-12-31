package voice.core.data.repo

import androidx.room.withTransaction
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.repo.internals.AppDb

@ContributesBinding(AppScope::class)
public class FileChangeRepoImpl(
  private val db: AppDb,
  private val contentRepo: BookContentRepoImpl,
  private val chapterRepo: ChapterRepoImpl,
) : FileChangeRepo {
  override suspend fun replace(
    previous: BookContent,
    files: List<Chapter>,
    remap: (ChapterId, Long) -> BookPosition?,
    update: (BookContent) -> BookContent?,
  ): Boolean = contentRepo.withBooksLocked { books ->
    val current = books.find { it.id == previous.id } ?: return@withBooksLocked false
    if (current.chapters != previous.chapters || current.isActive != previous.isActive)
      return@withBooksLocked false
    val updated = update(current) ?: return@withBooksLocked false
    // order: A retry needs the old lengths when new files use the same IDs.
    withContext(NonCancellable) {
      db.withTransaction {
        db.chapterDao().insertAll(files)
        db.bookContentDao().insertAll(listOf(updated))
        movePositions(current.id, remap)
      }
      contentRepo.pendingEpisodeBookmarks.replaceAll { deleted, position ->
        if (deleted.bookmark.bookId != current.id) position
        else remap(position.chapterId, position.positionInChapter) ?: position
      }
      chapterRepo.publish(files)
      contentRepo.publish(books, listOf(updated))
    }
    true
  }

  private suspend fun movePositions(id: BookId, remap: (ChapterId, Long) -> BookPosition?) {
    val bookmarks = db.bookmarkDao()
    for (note in bookmarks.forBook(id)) {
      val place = remap(note.chapterId, note.time) ?: continue
      bookmarks.addBookmark(note.copy(chapterId = place.chapterId, time = place.positionInChapter))
    }
    val history = db.listeningEventDao()
    val moved =
      history.forBook(id).mapNotNull { event ->
        val from = remap(event.chapterId, event.time)
        val to = event.toChapterId?.let { remap(it, event.toTime ?: 0) }
        event
          .copy(
            chapterId = from?.chapterId ?: event.chapterId,
            time = from?.positionInChapter ?: event.time,
            toChapterId = to?.chapterId ?: event.toChapterId,
            toTime = to?.positionInChapter ?: event.toTime,
          )
          .takeIf { it != event }
      }
    if (moved.isNotEmpty()) history.update(moved)
  }
}
