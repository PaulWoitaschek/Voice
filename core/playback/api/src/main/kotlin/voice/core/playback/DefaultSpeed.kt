package voice.core.playback

import kotlin.time.Instant
import voice.core.data.Book

inline fun Book.withDefaultSpeed(speed: () -> Float): Book {
  // compat: books from before lastPlayedAt existed have none but can have a speed of their own
  return if (
    content.lastPlayedAt == Instant.fromEpochMilliseconds(0) && content.playbackSpeed == 1F
  ) {
    update { it.copy(playbackSpeed = speed()) }
  } else {
    this
  }
}
