package voice.features.bookmark

import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.Bookmark
import voice.core.data.repo.BookmarkRepo

internal class FakeBookmarkRepo(private val clock: Clock) : BookmarkRepo {

  val bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())

  override suspend fun deleteBookmark(id: Bookmark.Id) {
    bookmarks.update { bookmarks -> bookmarks.filterNot { it.id == id } }
  }

  override suspend fun addBookmark(bookmark: Bookmark) {
    bookmarks.update { bookmarks -> bookmarks.filterNot { it.id == bookmark.id } + bookmark }
  }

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
        chapterId = book.content.currentChapter,
        title = title,
        time = book.content.positionInChapter,
        addedAt = clock.now(),
        id = Bookmark.Id.random(),
      )
    addBookmark(bookmark)
    return bookmark
  }

  override suspend fun bookmarks(book: BookContent): List<Bookmark> = bookmarks.value

  override fun bookmarksFlow(book: BookContent): Flow<List<Bookmark>> = bookmarks

  override fun flow(): Flow<List<Bookmark>> = bookmarks
}
