package voice.core.data.repo.internals.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import voice.core.data.BookId
import voice.core.data.ListeningSession
import voice.core.data.ServerListeningSession

@Dao
public interface ListeningSessionDao {

  @Upsert public suspend fun upsert(session: ListeningSession): Long

  @Query("SELECT * FROM listening_session") public fun all(): Flow<List<ListeningSession>>

  @Transaction
  public suspend fun saveServerSessions(
    source: String,
    sessions: List<ServerListeningSession>,
  ) {
    clearServerFinishes(source)
    upsertServerSessions(sessions)
  }

  @Query(
    "DELETE FROM server_listening_session WHERE source = :source AND finishedAtMillis IS NOT NULL",
  )
  public suspend fun clearServerFinishes(source: String)

  @Upsert public suspend fun upsertServerSessions(sessions: List<ServerListeningSession>)

  @Query("SELECT * FROM server_listening_session")
  public fun serverSessions(): Flow<List<ServerListeningSession>>

  @Query(
    """
    SELECT SUM(
      CASE WHEN startedAtMillis >= :fromMillis AND startedAtMillis < :toMillis
      THEN listenedMillis ELSE 0 END
    ) FROM server_listening_session WHERE listenedMillis > 0
    """,
  )
  public fun serverListenedMillis(
    fromMillis: Long,
    toMillis: Long,
  ): Flow<Long?>

  // platform: SUM of no rows is null
  @Query(
    """
    SELECT SUM(
      CASE WHEN (startedAtMillis / 1000 + utcOffsetSeconds) / 86400 >= :fromDay
        AND (startedAtMillis / 1000 + utcOffsetSeconds) / 86400 < :toDay
      THEN listenedMillis ELSE 0 END
    ) FROM listening_session
    """,
  )
  public fun listenedMillisOnDays(
    fromDay: Long,
    toDay: Long,
  ): Flow<Long?>

  @Query(
    "SELECT COALESCE(SUM(listenedMillis), 0) FROM listening_session WHERE startedAtMillis >= :from AND startedAtMillis < :to",
  )
  public suspend fun listenedMillis(
    from: Long,
    to: Long,
  ): Long

  @Query(
    """
    SELECT COUNT(DISTINCT (startedAtMillis / 1000 + utcOffsetSeconds) / 86400) FROM listening_session
    WHERE startedAtMillis >= :from AND startedAtMillis < :to AND listenedMillis > 0
    """,
  )
  public suspend fun listeningDays(
    from: Long,
    to: Long,
  ): Int

  @Query(
    """
    SELECT bookId, MAX(endedAtMillis) AS atMillis FROM listening_session
    WHERE startedAtMillis >= :from AND startedAtMillis < :to AND reachedEnd = 1
    GROUP BY bookId ORDER BY atMillis DESC
    """,
  )
  public suspend fun finishedBooks(
    from: Long,
    to: Long,
  ): List<FinishedBookRow>

  @Query("UPDATE listening_session SET bookId = :to WHERE bookId IN (:from)")
  public suspend fun moveToBook(
    from: List<@JvmSuppressWildcards BookId>,
    to: BookId,
  )
}

public data class FinishedBookRow(
  val bookId: BookId,
  val atMillis: Long,
)
