package voice.core.sleeptimer

import java.time.LocalTime

fun isTimeInRange(
  currentTime: LocalTime,
  startTime: LocalTime,
  endTime: LocalTime,
): Boolean {
  return if (startTime <= endTime) {
    currentTime.isAfter(startTime) && currentTime.isBefore(endTime)
  } else {
    currentTime.isAfter(startTime) || currentTime.isBefore(endTime)
  }
}
