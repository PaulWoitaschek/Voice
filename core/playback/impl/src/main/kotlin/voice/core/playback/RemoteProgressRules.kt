package voice.core.playback

import kotlin.math.abs
import kotlin.time.Instant
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.playback.history.PlaybackPosition

internal data class RemoteChange(
  val target: PlaybackPosition,
  val playedAt: Instant,
  val speed: Float?,
)

internal val RemotePosition.change: RemoteChange
  get() = RemoteChange(PlaybackPosition(book.id, chapterId, positionInChapter), playedAt, speed)

internal class FailedImport(position: RemotePosition) {
  val change = position.change
  private val originalSpeed = position.book.content.playbackSpeed

  fun retry(position: RemotePosition): RemotePosition =
    if (change == position.change && originalSpeed != position.book.content.playbackSpeed) {
      position.copy(speed = null)
    } else position
}

internal fun CommandEffect.conflictsWith(proposal: RemotePosition, commandBook: BookId): Boolean =
  commandBook == proposal.book.id &&
    when (this) {
      CommandEffect.Position -> true
      CommandEffect.Speed -> proposal.speed != null
      CommandEffect.Settings -> false
    }

internal fun RemotePosition.startsAt(position: PlaybackPosition): Boolean =
  position.bookId == book.id &&
    position.chapterId == book.content.currentChapter &&
    abs(position.time - book.content.positionInChapter) <= 1

internal fun RemotePosition.check(
  current: BookContent,
  blocked: Boolean = false,
): RemotePositionResult =
  when {
    current.chapters != book.content.chapters || chapterId !in current.chapters ->
      RemotePositionResult.Retry
    blocked ||
      current.currentChapter != book.content.currentChapter ||
      current.positionInChapter != book.content.positionInChapter ||
      current.lastPlayedAt != book.content.lastPlayedAt ||
      (speed != null && book.content.playbackSpeed != current.playbackSpeed) ->
      RemotePositionResult.LocalChange
    current.currentChapter == chapterId &&
      current.positionInChapter == positionInChapter &&
      (speed == null || speed == current.playbackSpeed) -> RemotePositionResult.AlreadyCurrent
    else -> RemotePositionResult.Applied
  }

internal fun RemotePosition.applyTo(current: BookContent): BookContent =
  current.copy(
    currentChapter = chapterId,
    positionInChapter = positionInChapter,
    lastPlayedAt = playedAt,
    playbackSpeed = speed ?: current.playbackSpeed,
  )
