package voice.core.playback

import kotlin.math.abs
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.positionIn
import voice.core.data.progress
import voice.core.data.withProgress
import voice.core.playback.history.PlaybackPosition

internal val RemotePosition.target: PlaybackPosition
  get() {
    val position = progress.positionIn(book.chapters)
    return PlaybackPosition(book.id, position.chapterId, position.positionInChapter)
  }

internal fun RemotePosition.startsAt(position: PlaybackPosition, ended: Boolean): Boolean =
  position.bookId == book.id &&
    position.chapterId == book.currentChapter.id &&
    ((ended && book.content.status == BookCategory.FINISHED) ||
      abs(position.time - book.positionInChapter) <= 1)

internal fun RemotePosition.check(
  current: BookContent,
  blocked: Boolean,
): RemotePositionResult =
  when {
    current.chapters != book.content.chapters || target.chapterId !in current.chapters ->
      RemotePositionResult.Retry
    blocked ||
      current.progress != book.content.progress ||
      current.lastPlayedAt != book.content.lastPlayedAt -> RemotePositionResult.LocalChange
    current.progress == progress -> RemotePositionResult.AlreadyCurrent
    else -> RemotePositionResult.Applied
  }

internal fun RemotePosition.applyTo(current: BookContent): BookContent =
  current.withProgress(progress).copy(lastPlayedAt = playedAt)
