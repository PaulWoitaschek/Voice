package voice.core.audiobookshelf.sync

import kotlin.math.abs
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.data.Book
import voice.core.data.BookCategory

private const val POSITION_TOLERANCE_MS = 1_500

internal sealed interface ProgressAction {
  data class Send(val previous: SyncedProgress?) : ProgressAction

  sealed interface Local : ProgressAction

  data class Import(val progress: SyncedProgress) : Local

  data class Confirm(val progress: SyncedProgress) : Local

  data object Keep : Local
}

internal fun Book.decide(
  previous: SyncedProgress?,
  server: AbsMediaProgress?,
  playing: Boolean,
  beforeLibrary: Boolean,
): ProgressAction {
  // guard: a new length means that the position belongs to the replacement files.
  if (
    server != null &&
      ((!server.isFinished && server.currentTime * 1000 > duration + POSITION_TOLERANCE_MS) ||
        (beforeLibrary &&
          server.duration > 0 &&
          abs(server.duration * 1000 - duration) > POSITION_TOLERANCE_MS))
  ) {
    return ProgressAction.Keep
  }
  // compat: Older confirmations can put a finished book in the middle of a file.
  val synced =
    if (previous?.finished == true && previous.positionMs != duration)
      previous.copy(positionMs = duration)
    else previous
  val localChanged = movedAwayFrom(synced)
  val newer = server?.takeIf { it.lastUpdate > (synced?.serverLastUpdate ?: -1) }
  if (newer != null) {
    val remote =
      SyncedProgress(
        positionMs =
          if (newer.isFinished) duration
          else (newer.currentTime * 1000).toLong().coerceIn(0, duration),
        finished = newer.isFinished,
        serverLastUpdate = newer.lastUpdate,
      )
    if (synced == null || remote.differsFrom(synced)) {
      return when {
        localChanged &&
          (playing || content.lastPlayedAt.toEpochMilliseconds() > newer.lastUpdate) ->
          ProgressAction.Send(remote)
        playing -> ProgressAction.Keep
        else -> ProgressAction.Import(remote)
      }
    }
    // format: the server returns our own position with a new timestamp.
    if (localChanged) return ProgressAction.Send(remote)
    return ProgressAction.Confirm(synced.copy(serverLastUpdate = newer.lastUpdate))
  }
  return when {
    localChanged -> ProgressAction.Send(synced)
    synced != null && synced != previous -> ProgressAction.Confirm(synced)
    else -> ProgressAction.Keep
  }
}

internal fun Book.movedAwayFrom(progress: SyncedProgress?): Boolean {
  if (progress == null) {
    return content.status != BookCategory.NOT_STARTED ||
      content.lastPlayedAt.toEpochMilliseconds() > 0
  }
  return content.status != progress.status ||
    (content.status == BookCategory.CURRENT &&
      abs(position - progress.positionMs) > POSITION_TOLERANCE_MS)
}

private fun SyncedProgress.differsFrom(other: SyncedProgress): Boolean {
  return finished != other.finished ||
    (positionMs == 0L) != (other.positionMs == 0L) ||
    abs(positionMs - other.positionMs) > POSITION_TOLERANCE_MS
}
