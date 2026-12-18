package voice.core.data

import androidx.room.Entity

@Entity(tableName = "server_listening_session", primaryKeys = ["source", "sessionId"])
public data class ServerListeningSession(
  val source: String,
  val sessionId: String,
  val bookId: BookId,
  val title: String,
  val startedAtMillis: Long,
  val listenedMillis: Long,
  val finishedAtMillis: Long?,
)
