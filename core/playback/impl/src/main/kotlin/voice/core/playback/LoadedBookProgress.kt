package voice.core.playback

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import voice.core.data.repo.BookRepository
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.session.ActivePlayback

@SingleIn(AppScope::class)
@Inject
class LoadedBookProgress(
  private val bookRepository: BookRepository,
  private val coordinator: PlaybackCoordinator,
) {
  suspend fun applyIfLoaded(position: RemotePosition): RemotePositionResult? {
    if (!coordinator.loadedOrBusy(position.book.content)) return null
    return withContext(Dispatchers.Main.immediate) {
      val session = coordinator.session ?: return@withContext null
      applyLoaded(session, position)
    }
  }

  private suspend fun applyLoaded(
    session: ActivePlayback,
    position: RemotePosition,
  ): RemotePositionResult? {
    val book = position.book
    val from = session.position() ?: return null
    if (from.bookId != book.id || from.chapterId !in book.content.chapters) return null
    val target = session.target(position) ?: return RemotePositionResult.LocalChange
    if (
      coordinator.busy(book.id) ||
        !position.startsAt(from, session.player.playbackFacts().ended) ||
        !session.readyAt(from, target)
    )
      return RemotePositionResult.LocalChange

    val updater = session.positionUpdater
    updater.trackPositionChanges()
    val result = saveProgress { saveLoaded(position, updater) } ?: return RemotePositionResult.Retry
    if (result != RemotePositionResult.Applied) return result

    if (coordinator.session !== session || session.position()?.bookId != book.id) return result
    val keepPosition = updater.positionChanged || coordinator.hasPositionChange(book.id)
    if (!keepPosition && session.readyAt(from, target)) {
      session.seek(position, from, target)
    } else if (session.position() == from) {
      updater.saveCurrentPosition()
    }
    return result
  }

  private suspend fun saveLoaded(
    position: RemotePosition,
    updater: PositionUpdater,
  ): RemotePositionResult {
    val request = currentCoroutineContext()
    var result = RemotePositionResult.Retry
    // order: Cancellation after a commit must not leave the player at the previous position.
    withContext(NonCancellable) {
      bookRepository.updateBook(position.book.id) { current ->
        request.ensureActive()
        result =
          position.check(
            current,
            blocked = updater.positionChanged || coordinator.hasPositionChange(current.id),
          )
        if (result == RemotePositionResult.Applied) position.applyTo(current) else current
      }
    }
    return result
  }
}
