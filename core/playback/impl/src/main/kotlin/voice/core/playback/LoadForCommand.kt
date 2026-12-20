package voice.core.playback

import androidx.media3.common.Player
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition

internal fun Player.loadForCommand(
  items: MediaItemsWithStartPosition,
  action: PlaybackAction,
  useLivePosition: Boolean,
) {
  val index = currentMediaItemIndex
  val sameItem =
    index in items.mediaItems.indices &&
      items.mediaItems[index].mediaId == currentMediaItem?.mediaId
  when {
    sameItem && action == PlaybackAction.Restart && index == items.mediaItems.lastIndex ->
      setMediaItems(items.mediaItems, 0, 0)
    sameItem && useLivePosition -> setMediaItems(items.mediaItems, index, currentPosition)
    else -> setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
  }
  prepare()
}
