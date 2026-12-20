package voice.core.playback.playstate

import androidx.media3.common.MediaItem
import voice.core.playback.session.bookId
import voice.core.playback.session.realChapterId
import voice.core.playback.session.toMediaIdOrNull

internal fun PlayStateManager.onMediaItemChanged(item: MediaItem?) {
  val id = item?.mediaId?.toMediaIdOrNull()
  onChapterChanged(id?.bookId, id?.realChapterId)
}
