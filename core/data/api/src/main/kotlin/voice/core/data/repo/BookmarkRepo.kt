package voice.core.data.repo

import kotlinx.coroutines.flow.Flow
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.Bookmark

public interface BookmarkRepo {
  public suspend fun deleteBookmark(id: Bookmark.Id)

  public suspend fun addBookmark(bookmark: Bookmark)

  public suspend fun updateBookmark(
    id: Bookmark.Id,
    update: (Bookmark) -> Bookmark,
  )

  public suspend fun replaceBookmark(
    expected: Bookmark?,
    replacement: Bookmark?,
  ): Boolean

  @IgnorableReturnValue
  public suspend fun addBookmarkAtBookPosition(
    book: Book,
    title: String?,
  ): Bookmark

  public suspend fun bookmarks(book: BookContent): List<Bookmark>

  public fun bookmarksFlow(book: BookContent): Flow<List<Bookmark>>

  public fun flow(): Flow<List<Bookmark>>
}
