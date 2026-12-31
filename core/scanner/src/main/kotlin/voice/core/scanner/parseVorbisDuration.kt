package voice.core.scanner

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * format: Parses a vorbis chapter duration, i.e. 01:54:12.8 See
 * [Chapter Extension](https://wiki.xiph.org/Chapter_Extension)
 */
internal fun parseVorbisDuration(value: String): Duration? {
  val split = value.substringBefore("-->").trimEnd().split(":")
  if (split.size != 3) return null
  val hours = split[0].toLongOrNull() ?: return null
  val minutes = split[1].toLongOrNull() ?: return null
  val seconds = split[2].toDoubleOrNull() ?: return null
  if (hours < 0 || minutes < 0 || seconds < 0 || !seconds.isFinite()) return null
  return (hours.hours + minutes.minutes + seconds.seconds).takeIf { it.isFinite() }
}
