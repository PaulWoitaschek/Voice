package voice.core.playback

import android.database.sqlite.SQLiteException
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger

internal fun RemotePosition.check(
  current: BookContent,
  blocked: Boolean = false,
): RemotePositionResult =
  when {
    current.chapters != book.content.chapters || chapterId !in current.chapters ->
      RemotePositionResult.Retry
    blocked ||
      current.currentChapter != book.content.currentChapter ||
      current.positionInChapter != book.content.positionInChapter ||
      current.lastPlayedAt != book.content.lastPlayedAt ||
      (speed != null && book.content.playbackSpeed != current.playbackSpeed) ->
      RemotePositionResult.LocalChange
    current.currentChapter == chapterId &&
      current.positionInChapter == positionInChapter &&
      (speed == null || speed == current.playbackSpeed) -> RemotePositionResult.AlreadyCurrent
    else -> RemotePositionResult.Applied
  }

internal fun RemotePosition.applyTo(current: BookContent): BookContent =
  current.copy(
    currentChapter = chapterId,
    positionInChapter = positionInChapter,
    lastPlayedAt = playedAt,
    playbackSpeed = speed ?: current.playbackSpeed,
  )

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class RemoteProgressImpl(
  private val bookRepository: BookRepository,
  private val coordinator: PlaybackCoordinator,
) : RemoteProgress {
  override suspend fun apply(positions: List<RemotePosition>): Map<BookId, RemotePositionResult> {
    val results = mutableMapOf<BookId, RemotePositionResult>()
    val unloaded = mutableMapOf<BookId, RemotePosition>()
    for (position in positions) {
      val id = position.book.id
      val current = bookRepository.get(id)?.content
      val result =
        current?.let { position.check(it, blocked = coordinator.busy(id)) }
          ?: RemotePositionResult.Retry
      results[id] = result
      if (result != RemotePositionResult.Applied) continue
      val seek = saveProgress { coordinator.applyRemotePosition(position) }
      when (seek) {
        null -> results[id] = RemotePositionResult.Retry
        RemoteSeek.Rejected -> results[id] = RemotePositionResult.LocalChange
        RemoteSeek.Applied -> Unit
        RemoteSeek.StoreOnly -> {
          unloaded[id] = position
          results[id] = RemotePositionResult.Retry
        }
      }
    }
    if (unloaded.isNotEmpty()) {
      // perf: Each write updates the whole library.
      val saved = mutableMapOf<BookId, RemotePositionResult>()
      val _ = saveProgress {
        coordinator.writeRemotePositions {
          bookRepository.updateBooks(unloaded.keys) { current ->
            val position = unloaded.getValue(current.id)
            val result = position.check(current, blocked = coordinator.loadedOrBusy(current))
            saved[current.id] = result
            if (result == RemotePositionResult.Applied) position.applyTo(current) else current
          }
        }
        results.putAll(saved)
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
