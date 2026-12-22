package voice.core.playback

import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.ChapterId

data class LivePlaybackState(
  val bookId: BookId,
  val chapterId: ChapterId,
  val positionMs: Long,
  val isPlaying: Boolean,
  val playbackSpeed: Float,
  val failure: PlaybackFailure? = null,
  val wantsPlayback: Boolean = isPlaying,
  val showsPauseButton: Boolean = isPlaying,
)

data class PlaybackFailure(val error: PlaybackError, val timestampMs: Long)

enum class PlaybackError {
  Network,
  FileAccess,
  UnsupportedFormat,
  Other,
}

fun Book.overlay(livePlaybackState: LivePlaybackState): Book {
  // guard: the player keeps its files when a scan finds that the book lost one of them
  return if (livePlaybackState.bookId == id && livePlaybackState.chapterId in content.chapters) {
    update {
      it.copy(
        status = if (livePlaybackState.wantsPlayback) BookCategory.CURRENT else it.status,
        currentChapter = livePlaybackState.chapterId,
        positionInChapter = livePlaybackState.positionMs,
        playbackSpeed = livePlaybackState.playbackSpeed,
      )
    }
  } else {
    this
  }
}
