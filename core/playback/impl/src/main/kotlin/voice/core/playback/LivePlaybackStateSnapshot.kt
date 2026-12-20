package voice.core.playback

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import voice.core.data.BookId
import voice.core.data.isStreamed
import voice.core.playback.session.bookId
import voice.core.playback.session.positionInChapter
import voice.core.playback.session.realChapterId
import voice.core.playback.session.toMediaIdOrNull

internal fun Player.playbackFacts(): PlaybackFacts {
  val ended = playbackState == Player.STATE_ENDED
  return PlaybackFacts(
    idle = playbackState == Player.STATE_IDLE,
    ended = ended,
    failed = playerError != null,
    playWhenReady = playWhenReady,
    atBookEnd =
      nextMediaItemIndex == C.INDEX_UNSET &&
        (ended || (duration != C.TIME_UNSET && currentPosition >= duration)),
  )
}

internal fun Player.livePlaybackStateSnapshot(bookId: BookId? = null): LivePlaybackState? {
  val mediaId = currentMediaItem?.mediaId?.toMediaIdOrNull() ?: return null
  val mediaItemBookId = mediaId.bookId ?: return null
  if (bookId != null && mediaItemBookId != bookId) {
    return null
  }
  val positionMs = currentPosition.takeUnless { it == C.TIME_UNSET || it < 0 } ?: return null
  val chapterId = mediaId.realChapterId ?: return null
  val positionInChapter = mediaId.positionInChapter(positionMs) ?: return null
  return LivePlaybackState(
    bookId = mediaItemBookId,
    chapterId = chapterId,
    positionMs = positionInChapter,
    isPlaying = isPlaying,
    wantsPlayback = playbackFacts().wantsPlayback,
    showsPauseButton = !showsPlayButton(),
    playbackSpeed = playbackParameters.speed,
    failure =
      playerError?.let { PlaybackFailure(it.toPlaybackError(mediaItemBookId), it.timestampMs) },
  )
}

private fun PlaybackException.toPlaybackError(bookId: BookId): PlaybackError =
  when (errorCode) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> PlaybackError.Network
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> PlaybackError.FileAccess
    // platform: Android can report a missing document as an unspecified I/O error.
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
      if (bookId.isStreamed) PlaybackError.Other else PlaybackError.FileAccess
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> PlaybackError.UnsupportedFormat
    else -> PlaybackError.Other
  }

// a11y: TalkBack's speech holds the book back, so a play button here makes TalkBack talk in a loop.
internal fun Player.showsPlayButton(): Boolean =
  Util.shouldShowPlayButton(this, /* shouldShowPlayIfSuppressed= */ false)
