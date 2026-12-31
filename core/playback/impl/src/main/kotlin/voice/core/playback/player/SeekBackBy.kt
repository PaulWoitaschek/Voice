package voice.core.playback.player

import androidx.media3.common.C
import androidx.media3.common.Player
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import voice.core.playback.session.MediaId
import voice.core.playback.session.durationMs
import voice.core.playback.session.toMediaIdOrNull

internal inline fun Player.seekBackBy(
  rewind: Duration,
  crossMediaItems: Boolean,
  resolveDuration: (Int) -> Long? = { index ->
    (getMediaItemAt(index).mediaId.toMediaIdOrNull() as? MediaId.ChapterMark)?.durationMs
  },
) {
  // platform: a seek in a long VBR MP3 can land minutes away, even when it targets the current
  // position
  if (rewind <= ZERO) return
  var currentPosition =
    currentPosition.takeUnless { it == C.TIME_UNSET }?.milliseconds?.coerceAtLeast(ZERO) ?: return
  var remaining = rewind
  var mediaItemIndex = currentMediaItemIndex.takeUnless { it == C.INDEX_UNSET } ?: return

  while (remaining > currentPosition) {
    if (!crossMediaItems) {
      seekTo(mediaItemIndex, 0)
      return
    }
    remaining -= currentPosition
    val previousMediaItemIndex = mediaItemIndex - 1
    if (previousMediaItemIndex < 0) {
      seekTo(0, 0)
      return
    }
    val duration =
      getMediaItemAt(previousMediaItemIndex).mediaMetadata.durationMs
        ?: resolveDuration(previousMediaItemIndex)
        ?: return
    currentPosition = duration.milliseconds
    mediaItemIndex = previousMediaItemIndex
  }

  seekTo(mediaItemIndex, (currentPosition - remaining).inWholeMilliseconds)
}
