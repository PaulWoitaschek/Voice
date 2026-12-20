package voice.core.playback

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.playback.history.PlaybackPosition

internal val RemotePosition.target: PlaybackPosition
  get() = PlaybackPosition(book.id, chapterId, positionInChapter)

internal class ImportRetries {
  private class Attempt(position: RemotePosition) {
    private val target = position.target
    private val playedAt = position.playedAt
    private val speed = position.speed
    val originalSpeed = position.book.content.playbackSpeed
    @Volatile var speedChanged = false

    fun matches(position: RemotePosition): Boolean =
      target == position.target && playedAt == position.playedAt && speed == position.speed
  }

  private val attempts = ConcurrentHashMap<BookId, Attempt>()

  fun speedChanged(id: BookId) {
    attempts[id]?.speedChanged = true
  }

  fun begin(position: RemotePosition): RemotePosition {
    if (position.speed == null) return position
    val attempt =
      attempts.compute(position.book.id) { _, last ->
        last?.takeIf { it.matches(position) } ?: Attempt(position)
      }!!
    return if (
      attempt.speedChanged || attempt.originalSpeed != position.book.content.playbackSpeed
    ) {
      position.copy(speed = null)
    } else position
  }

  fun finish(results: Map<BookId, RemotePositionResult>) {
    for ((id, result) in results) {
      if (result == RemotePositionResult.Applied || result == RemotePositionResult.AlreadyCurrent) {
        attempts.remove(id)
      }
    }
  }
}

internal fun CommandEffect.conflictsWith(proposal: RemotePosition, commandBook: BookId): Boolean =
  commandBook == proposal.book.id &&
    when (this) {
      CommandEffect.Position,
      CommandEffect.Reset -> true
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
