package voice.core.playback

import kotlin.math.abs
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.playback.history.PlaybackPosition

internal val RemotePosition.target: PlaybackPosition
  get() = PlaybackPosition(book.id, chapterId, positionInChapter)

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
