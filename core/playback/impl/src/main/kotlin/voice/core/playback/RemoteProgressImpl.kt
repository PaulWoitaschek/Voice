package voice.core.playback

import android.database.sqlite.SQLiteException
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.isStreamed
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.settings.LastPlaybackSpeedSetting

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class RemoteProgressImpl(
  private val bookRepository: BookRepository,
  private val coordinator: PlaybackCoordinator,
  private val loadedProgress: LoadedBookProgress,
  private val lastPlaybackSpeedSetting: LastPlaybackSpeedSetting,
) : RemoteProgress {

  override suspend fun apply(positions: List<RemotePosition>): Map<BookId, RemotePositionResult> =
    coordinator.writeRemotePositions {
      applyLocked(positions)
    }

  private suspend fun applyLocked(
    positions: List<RemotePosition>,
  ): Map<BookId, RemotePositionResult> {
    val results = mutableMapOf<BookId, RemotePositionResult>()
    val unloaded = mutableMapOf<BookId, RemotePosition>()
    for (position in positions) {
      val id = position.book.id
      val current = bookRepository.get(id)
      val result =
        if (current == null || current.chapters != position.book.chapters)
          RemotePositionResult.Retry
        else position.check(current.content, blocked = coordinator.busy(id))
      results[id] = result
      if (result != RemotePositionResult.Applied) continue
      val loaded = loadedProgress.applyIfLoaded(position)
      if (loaded == null) unloaded[id] = position
      results[id] = loaded ?: RemotePositionResult.Retry
    }
    if (unloaded.isNotEmpty()) {
      // perf: Each write updates the whole library.
      val saved = mutableMapOf<BookId, RemotePositionResult>()
      val _ = saveProgress {
        val defaultSpeed =
          if (unloaded.values.any { it.book.content.needsFolderSpeed })
            lastPlaybackSpeedSetting.await()
          else null
        bookRepository.updateBooks(unloaded.keys) { current ->
          val position = unloaded.getValue(current.id)
          val result = position.check(current, blocked = coordinator.loadedOrBusy(current))
          saved[current.id] = result
          if (result != RemotePositionResult.Applied) return@updateBooks current
          // order: Once sync sets lastPlayedAt, Play can no longer choose the default speed.
          val local =
            if (defaultSpeed != null && current.needsFolderSpeed)
              current.copy(playbackSpeed = defaultSpeed)
            else current
          position.applyTo(local)
        }
        results.putAll(saved)
      }
    }
    return results
  }
}

private val BookContent.needsFolderSpeed: Boolean
  get() = !id.isStreamed && needsDefaultSpeed

internal suspend fun <T> saveProgress(write: suspend () -> T): T? =
  try {
    write()
  } catch (e: SQLiteException) {
    Logger.w(e, "Could not save playback progress")
    null
  } catch (e: IOException) {
    Logger.w(e, "Could not save playback progress")
    null
  }
