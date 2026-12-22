package voice.core.data.repo.internals.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent

@Dao
public interface ListeningEventDao {

  @Insert public suspend fun insert(event: ListeningEvent)

  @Query("SELECT * FROM listening_event WHERE bookId = :bookId")
  public suspend fun forBook(bookId: BookId): List<ListeningEvent>

  @Update public suspend fun update(events: List<ListeningEvent>)

  @Query("SELECT * FROM listening_event WHERE bookId = :bookId ORDER BY atMillis DESC, id DESC")
  public fun events(bookId: BookId): Flow<List<ListeningEvent>>

  /**
   * product: The nights from the sleep timer's bookmarks are older than anything recorded and no
   * more come, so they don't count and stay.
   */
  @Query(
    """
    DELETE FROM listening_event WHERE bookId = :bookId AND type != 'SleepTimerSet' AND id NOT IN (
      SELECT id FROM listening_event WHERE bookId = :bookId AND type != 'SleepTimerSet'
      ORDER BY atMillis DESC, id DESC LIMIT :count
    )
    """,
  )
  public suspend fun keepNewest(
    bookId: BookId,
    count: Int,
  )

  @Query(
    """
    UPDATE listening_event SET bookId = :to, chapterId = :newChapterId
    WHERE bookId IN (:from) AND chapterId = :oldChapterId
    """,
  )
  public suspend fun moveChapter(
    from: List<@JvmSuppressWildcards BookId>,
    to: BookId,
    oldChapterId: ChapterId,
    newChapterId: ChapterId,
  )

  @Query(
    "UPDATE listening_event SET toChapterId = :newChapterId WHERE bookId = :bookId AND toChapterId = :oldChapterId",
  )
  public suspend fun moveJumpTarget(
    bookId: BookId,
    oldChapterId: ChapterId,
    newChapterId: ChapterId,
  )
}
