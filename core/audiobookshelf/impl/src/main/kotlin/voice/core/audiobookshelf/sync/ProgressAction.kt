package voice.core.audiobookshelf.sync

import kotlin.math.abs
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.data.Book

private const val POSITION_TOLERANCE_MS = 1_500

internal sealed interface ProgressAction {
  data class Send(val serverLastUpdate: Long) : ProgressAction

  sealed interface Local : ProgressAction

  data class Import(val progress: SyncedProgress) : Local

  data class Confirm(val progress: SyncedProgress) : Local

  data object Keep : Local
}

internal fun Book.decide(
  synced: SyncedProgress?,
  server: AbsMediaProgress?,
  playing: Boolean,
  beforeLibrary: Boolean,
): ProgressAction {
  // guard: a new length means that the position belongs to the replacement files.
  if (
    server != null &&
      (server.currentTime * 1000 > duration + POSITION_TOLERANCE_MS ||
        (beforeLibrary &&
          server.duration > 0 &&
          abs(server.duration * 1000 - duration) > POSITION_TOLERANCE_MS))
  ) {
    return ProgressAction.Keep
  }
  val localChanged = movedAwayFrom(synced)
  val newer = server?.takeIf { it.lastUpdate > (synced?.serverLastUpdate ?: -1) }
  if (newer != null) {
    val remote = progressOnServer(newer)
    if (synced == null || remote.differsFrom(synced)) {
      return when {
        localChanged &&
          (playing || content.lastPlayedAt.toEpochMilliseconds() > newer.lastUpdate) ->
          ProgressAction.Send(newer.lastUpdate)
        playing -> ProgressAction.Keep
        else -> ProgressAction.Import(remote)
      }
    }
    // format: the server returns our own position with a new timestamp.
    if (!localChanged)
      return ProgressAction.Confirm(synced.copy(serverLastUpdate = newer.lastUpdate))
  }
  return if (localChanged) ProgressAction.Send(newer?.lastUpdate ?: synced?.serverLastUpdate ?: 0)
  else ProgressAction.Keep
}

private fun Book.progressOnServer(server: AbsMediaProgress): SyncedProgress {
  val serverPosition = (server.currentTime * 1000).toLong().coerceIn(0, duration)
  return SyncedProgress(
    // product: a book finished elsewhere ends up at its end here, unless it is already in its last
    // seconds
    positionMs =
      if (server.isFinished && duration - serverPosition >= FINISHED_REMAINING_MS) {
        duration
      } else {
        serverPosition
      },
    finished = server.isFinished,
    serverLastUpdate = server.lastUpdate,
  )
}

internal fun Book.movedAwayFrom(progress: SyncedProgress?): Boolean {
  if (progress == null) return position > 0
  return isFinished != progress.finished ||
    abs(position - progress.positionMs) > POSITION_TOLERANCE_MS
}

private fun SyncedProgress.differsFrom(other: SyncedProgress): Boolean {
  return finished != other.finished || abs(positionMs - other.positionMs) > POSITION_TOLERANCE_MS
}
