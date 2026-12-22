package voice.core.data.repo.internals.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import voice.core.data.BookId
import voice.core.data.Bookmark
import voice.core.data.ChapterId

@Dao
public interface BookmarkDao {

  @Query("DELETE FROM bookmark2 WHERE id = :id") public suspend fun deleteBookmark(id: Bookmark.Id)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  public suspend fun addBookmark(bookmark: Bookmark)

  @Query("SELECT * FROM bookmark2 WHERE id = :id")
  public suspend fun get(id: Bookmark.Id): Bookmark?

  @Query("SELECT * FROM bookmark2") public suspend fun all(): List<Bookmark>

  @Query("SELECT * FROM bookmark2 WHERE bookId = :bookId")
  public suspend fun forBook(bookId: BookId): List<Bookmark>

  @Query("SELECT * FROM bookmark2 WHERE chapterId IN(:chapters)")
  public suspend fun allForChapters(chapters: List<@JvmSuppressWildcards ChapterId>): List<Bookmark>
}
