package voice.core.data.repo

import androidx.room.withTransaction
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Bookmark
import voice.core.data.Chapter
import voice.core.data.entryAt
import voice.core.data.isBookmarkTimeTaken
import voice.core.data.isCatalogSeries
import voice.core.data.isRemote
import voice.core.data.positionInBook
import voice.core.data.repo.internals.AppDb
import voice.core.data.repo.internals.dao.BookmarkDao
import voice.core.data.runForMaxSqlVariableNumber

@ContributesBinding(AppScope::class)
public class BookmarkRepoImpl
internal constructor(
  private val dao: BookmarkDao,
  private val appDb: AppDb,
  private val clock: Clock,
  private val contentRepo: BookContentRepoImpl,
  private val chapterRepo: ChapterRepo,
) : BookmarkRepo {

  override suspend fun deleteBookmark(id: Bookmark.Id): DeletedBookmark? =
    contentRepo.withBooksLocked { books ->
      appDb.withTransaction {
        val note = dao.get(id) ?: return@withTransaction null
        val time = books.serverFiles(note.bookId)?.positionInBook(note.chapterId, note.time)
        dao.deleteBookmark(id)
        val deleted = DeletedBookmark(note, time)
        if (note.bookId.isCatalogSeries) {
          contentRepo.pendingEpisodeBookmarks[deleted] = BookPosition(note.chapterId, note.time)
        }
        deleted
      }
    }

  override suspend fun restoreBookmark(deleted: DeletedBookmark) {
    val note = deleted.bookmark
    contentRepo.withBooksLocked { books ->
      val position =
        contentRepo.pendingEpisodeBookmarks.remove(deleted)
          ?: deleted.positionInBook?.let {
            books.serverFiles(note.bookId)?.entryAt(it, preferEndOf = note.chapterId)
          }
      dao.addBookmark(
        if (position == null) note
        else note.copy(chapterId = position.chapterId, time = position.positionInChapter),
      )
    }
  }

  private suspend fun List<BookContent>.serverFiles(id: BookId): List<Chapter>? {
    if (!id.isRemote) return null
    val ids = find { it.id == id }?.chapters ?: return null
    return chapterRepo.get(ids).takeIf { it.size == ids.size }
  }

  override suspend fun updateBookmark(
    id: Bookmark.Id,
    update: (Bookmark) -> Bookmark,
  ) {
    contentRepo.withBooksLocked { books ->
      appDb.withTransaction {
        val current = dao.get(id) ?: return@withTransaction
        val updated = update(current)
        require(updated.id == id)
        // guard: sync can add a bookmark after the editor checked the time.
        val taken =
          updated.time != current.time &&
            books
              .serverFiles(current.bookId)
              ?.isBookmarkTimeTaken(updated, dao.forBook(current.bookId)) == true
        dao.addBookmark(if (taken) updated.copy(time = current.time) else updated)
      }
    }
  }

  override suspend fun replaceBookmark(
    expected: Bookmark?,
    replacement: Bookmark?,
  ): Boolean {
    val id = expected?.id ?: requireNotNull(replacement).id
    require(replacement == null || replacement.id == id)
    return appDb.withTransaction {
      if (dao.get(id) != expected) return@withTransaction false
      if (replacement == null) dao.deleteBookmark(id) else dao.addBookmark(replacement)
      true
    }
  }

  override suspend fun addBookmarkAtBookPosition(
    book: Book,
    title: String?,
  ): Bookmark {
    return withContext(Dispatchers.IO) {
      val bookMark =
        Bookmark(
          title = title,
          time = book.positionInChapter,
          id = Bookmark.Id.random(),
          addedAt = clock.now(),
          chapterId = book.currentChapter.id,
          bookId = book.id,
        )
      dao.addBookmark(bookMark)
      bookMark
    }
  }

  override suspend fun bookmarks(book: BookContent): List<Bookmark> {
    val notes = appDb.withTransaction {
      book.chapters.runForMaxSqlVariableNumber { dao.allForChapters(it) }
    }
    return if (book.id.isCatalogSeries) notes.filter { it.bookId == book.id } else notes
  }

  override fun bookmarksFlow(book: BookContent): Flow<List<Bookmark>> {
    return appDb.invalidationTracker.createFlow(BOOKMARK_TABLE).map { bookmarks(book) }
  }

  override fun flow(): Flow<List<Bookmark>> {
    return appDb.invalidationTracker.createFlow(BOOKMARK_TABLE).map { dao.all() }
  }

  private companion object {
    const val BOOKMARK_TABLE = "bookmark2"
  }
}
