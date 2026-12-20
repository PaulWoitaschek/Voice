package voice.core.playback

import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookContent

// compat: Books from before lastPlayedAt can have a speed of their own.
val BookContent.needsDefaultSpeed: Boolean
  get() = lastPlayedAt == Instant.fromEpochMilliseconds(0) && playbackSpeed == 1F

inline fun Book.withDefaultSpeed(speed: () -> Float): Book =
  if (content.needsDefaultSpeed) update { it.copy(playbackSpeed = speed()) } else this
