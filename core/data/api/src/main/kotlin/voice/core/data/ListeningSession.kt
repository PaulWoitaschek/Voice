package voice.core.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * product: A stretch of listening to one book, kept on the device for listening stats.
 *
 * Short breaks don't end a session: playing on within a few minutes continues it. Only the time
 * actually spent playing counts towards [listenedMillis].
 */
@Entity(
  tableName = "listening_session",
  indices =
    [
      Index(value = ["startedAtMillis"]),
      Index(value = ["bookId"]),
    ],
)
public data class ListeningSession(
  val bookId: BookId,
  val startedAtMillis: Long,
  val endedAtMillis: Long,
  val listenedMillis: Long,
  val audioMillis: Long,
  val utcOffsetSeconds: Int,
  val reachedEnd: Boolean,
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
)
