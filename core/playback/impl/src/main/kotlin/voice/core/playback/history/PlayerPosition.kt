package voice.core.playback.history

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import voice.core.playback.session.bookId
import voice.core.playback.session.positionInChapter
import voice.core.playback.session.realChapterId
import voice.core.playback.session.toMediaIdOrNull

internal fun Player.playbackPosition(): PlaybackPosition? {
  val item = currentMediaItem ?: return null
  val positionMs = currentPosition.takeIf { it >= 0 } ?: return null
  return item.playbackPosition(positionMs)
}

internal fun Player.playbackPosition(
  mediaItemIndex: Int,
  positionInMediaItemMs: Long,
): PlaybackPosition? {
  if (mediaItemIndex !in 0 until mediaItemCount) return null
  return getMediaItemAt(mediaItemIndex).playbackPosition(positionInMediaItemMs)
}

private fun MediaItem.playbackPosition(positionInMediaItemMs: Long): PlaybackPosition? {
  val id = mediaId.toMediaIdOrNull() ?: return null
  return PlaybackPosition(
    bookId = id.bookId ?: return null,
    chapterId = id.realChapterId ?: return null,
    time = id.positionInChapter(positionInMediaItemMs.coerceAtLeast(0)) ?: return null,
  )
}
