package voice.core.foldersync

import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.Bookmark
import voice.core.data.repo.BookmarkRepo
import voice.core.data.repo.DeletedBookmark

class MemoryBookmarkRepo(vararg bookmarks: Bookmark) : BookmarkRepo {

  val bookmarks = MutableStateFlow(bookmarks.toList())

  override suspend fun deleteBookmark(id: Bookmark.Id): DeletedBookmark? {
    val note = bookmarks.value.find { it.id == id } ?: return null
    bookmarks.update { bookmarks -> bookmarks.filterNot { it.id == id } }
    return DeletedBookmark(note, null)
  }

  override suspend fun restoreBookmark(deleted: DeletedBookmark) = addBookmark(deleted.bookmark)

  private fun addBookmark(bookmark: Bookmark) {
    bookmarks.update { bookmarks -> bookmarks.filterNot { it.id == bookmark.id } + bookmark }
  }

  override suspend fun updateBookmark(
    id: Bookmark.Id,
    update: (Bookmark) -> Bookmark,
  ): Unit = error("Sync must check the expected bookmark")

  override suspend fun replaceBookmark(
    expected: Bookmark?,
    replacement: Bookmark?,
  ): Boolean {
    val id = expected?.id ?: requireNotNull(replacement).id
    if (bookmarks.value.find { it.id == id } != expected) return false
    if (replacement == null) deleteBookmark(id) else addBookmark(replacement)
    return true
  }

  override suspend fun addBookmarkAtBookPosition(
    book: Book,
    title: String?,
  ): Bookmark {
    val bookmark =
      Bookmark(
        bookId = book.id,
        chapterId = book.currentChapter.id,
        title = title,
        time = book.positionInChapter,
        addedAt = Instant.fromEpochMilliseconds(0),
        id = Bookmark.Id.random(),
      )
    addBookmark(bookmark)
    return bookmark
  }

  override suspend fun bookmarks(book: BookContent): List<Bookmark> =
    bookmarks.value.filter { it.chapterId in book.chapters }

  override fun bookmarksFlow(book: BookContent): Flow<List<Bookmark>> = bookmarks.map {
    bookmarks(book)
  }

  override fun flow(): Flow<List<Bookmark>> = bookmarks
}
