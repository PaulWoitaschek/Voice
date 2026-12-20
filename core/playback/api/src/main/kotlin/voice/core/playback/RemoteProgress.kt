package voice.core.playback

import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.ChapterId

enum class RemotePositionResult {
  Applied,
  AlreadyCurrent,
  LocalChange,
  Retry,
}

data class RemotePosition(
  val book: Book,
  val chapterId: ChapterId,
  val positionInChapter: Long,
  val playedAt: Instant,
  val speed: Float? = null,
)

interface RemoteProgress {
  suspend fun apply(position: RemotePosition): RemotePositionResult =
    apply(listOf(position)).getValue(position.book.id)

  suspend fun apply(positions: List<RemotePosition>): Map<BookId, RemotePositionResult>
}
