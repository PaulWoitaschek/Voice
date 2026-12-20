package voice.core.playback

import android.database.sqlite.SQLiteException
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import voice.core.data.BookId
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class RemoteProgressImpl(
  private val bookRepository: BookRepository,
  private val coordinator: PlaybackCoordinator,
  private val loadedProgress: LoadedBookProgress,
) : RemoteProgress {
  private val failures = ConcurrentHashMap<BookId, FailedImport>()

  override suspend fun apply(positions: List<RemotePosition>): Map<BookId, RemotePositionResult> {
    val results = mutableMapOf<BookId, RemotePositionResult>()
    val unloaded = mutableMapOf<BookId, RemotePosition>()
    for (remote in positions) {
      val id = remote.book.id
      val position = failures[id]?.retry(remote) ?: remote
      val current = bookRepository.get(id)?.content
      val result =
        current?.let {
          position.check(it, blocked = coordinator.busy(id) || coordinator.conflictsWith(position))
        } ?: RemotePositionResult.Retry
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
        coordinator.writeRemotePositions {
          bookRepository.updateBooks(unloaded.keys) { current ->
            val position = unloaded.getValue(current.id)
            val result =
              position.check(
                current,
                blocked = coordinator.loadedOrBusy(current) || coordinator.conflictsWith(position),
              )
            saved[current.id] = result
            if (result == RemotePositionResult.Applied) position.applyTo(current) else current
          }
        }
        results.putAll(saved)
      }
    }
    for (position in positions) {
      val id = position.book.id
      when (results.getValue(id)) {
        RemotePositionResult.Retry ->
          if (position.speed != null) {
            failures.compute(id) { _, last ->
              last?.takeIf { it.change == position.change } ?: FailedImport(position)
            }
          }
        RemotePositionResult.Applied,
        RemotePositionResult.AlreadyCurrent -> failures.remove(id)
        RemotePositionResult.LocalChange -> Unit
      }
    }
    return results
  }
}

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
