package voice.core.playback

import kotlin.math.abs
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.isStreamed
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

internal fun RemotePosition.canApplyTo(current: BookContent, blocked: Boolean): Boolean =
  !blocked &&
    current.chapters == book.content.chapters &&
    target.chapterId in current.chapters &&
    current.progress == book.content.progress &&
    current.lastPlayedAt == book.content.lastPlayedAt

internal val BookContent.needsFolderSpeed: Boolean
  get() = !id.isStreamed && needsDefaultSpeed

internal fun RemotePosition.applyTo(current: BookContent, defaultSpeed: Float?): BookContent =
  current
    .withProgress(progress)
    .copy(
      lastPlayedAt = playedAt,
      playbackSpeed =
        if (defaultSpeed != null && current.needsFolderSpeed) defaultSpeed
        else current.playbackSpeed,
    )
