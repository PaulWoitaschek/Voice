package voice.core.playback

import android.database.sqlite.SQLiteException
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlinx.coroutines.flow.first
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ReadingProgress
import voice.core.data.isStreamed
import voice.core.data.progress
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class RemoteProgressImpl(
  private val bookRepository: BookRepository,
  private val coordinator: PlaybackCoordinator,
  private val loadedProgress: LoadedBookProgress,
  private val lastPlaybackSpeedStore: LastPlaybackSpeedStore,
  private val chapterTimer: ChapterTimer,
) : RemoteProgress {

  override suspend fun apply(positions: List<RemotePosition>): Set<BookId> =
    coordinator.writeRemotePositions {
      applyLocked(positions)
    }

  private suspend fun applyLocked(positions: List<RemotePosition>): Set<BookId> {
    val confirmable = mutableSetOf<BookId>()
    val unloaded = mutableMapOf<BookId, RemotePosition>()
    for (position in positions) {
      val id = position.book.id
      val current = bookRepository.get(id) ?: continue
      if (current.chapters != position.book.chapters) continue
      if (!position.canApplyTo(current.content, blocked = coordinator.busy(id))) continue
      if (current.content.progress == position.progress) {
        confirmable += id
        continue
      }
      when (loadedProgress.applyIfLoaded(position)) {
        LoadedProgressResult.Saved -> confirmable += id
        LoadedProgressResult.NotLoaded -> unloaded[id] = position
        LoadedProgressResult.Rejected -> Unit
      }
    }
    if (unloaded.isNotEmpty()) {
      // perf: Each write updates the whole library.
      val _ = saveProgress {
        val saved = mutableSetOf<BookId>()
        val defaultSpeed =
          if (unloaded.values.any { it.book.content.needsFolderSpeed })
            lastPlaybackSpeedStore.data.first()
          else null
        bookRepository.updateBooks(unloaded.keys) { current ->
          val position = unloaded.getValue(current.id)
          if (!position.canApplyTo(current, blocked = coordinator.loadedOrBusy(current)))
            return@updateBooks current
          saved += current.id
          // order: Once sync sets lastPlayedAt, Play can no longer choose the default speed.
          val local =
            if (defaultSpeed != null && current.needsFolderSpeed)
              current.copy(playbackSpeed = defaultSpeed)
            else current
          position.applyTo(local)
        }
        confirmable += saved
        chapterTimer.disableFor(
          saved.filter { unloaded.getValue(it).progress == ReadingProgress.Finished },
        )
      }
    }
    return confirmable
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
