package voice.core.playback

import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.ReadingProgress

enum class RemotePositionResult {
  Applied,
  AlreadyCurrent,
  LocalChange,
  Retry,
}

data class RemotePosition(
  val book: Book,
  val progress: ReadingProgress,
  val playedAt: Instant,
)

interface RemoteProgress {
  suspend fun apply(positions: List<RemotePosition>): Map<BookId, RemotePositionResult>
}
