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
import voice.core.playback.playstate.PositionUpdater.LocalChanges
import voice.core.playback.session.ActivePlayback

@SingleIn(AppScope::class)
@Inject
class LoadedBookProgress(
  private val bookRepository: BookRepository,
  private val coordinator: PlaybackCoordinator,
) {
  suspend fun applyIfLoaded(position: RemotePosition): RemotePositionResult? =
    withContext(Dispatchers.Main.immediate) {
      coordinator.writeRemotePositions {
        val session = coordinator.session ?: return@writeRemotePositions null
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
        coordinator.conflictsWith(position) ||
        !position.startsAt(from) ||
        !session.readyAt(from, target) ||
        (position.speed != null && !session.matchesSpeed(book.content.playbackSpeed))
    )
      return RemotePositionResult.LocalChange

    val updater = session.positionUpdater
    val edits = updater.trackChanges()
    val result = saveProgress { saveLoaded(position, edits) } ?: return RemotePositionResult.Retry
    if (result != RemotePositionResult.Applied) return result

    if (coordinator.session !== session || session.position()?.bookId != book.id) return result
    val keepPosition =
      edits.positionChanged ||
        coordinator.hasCommand(book.id, CommandEffect.Position) ||
        coordinator.hasCommand(book.id, CommandEffect.Reset)
    if (!keepPosition && session.readyAt(from, target)) {
      session.seek(position, from, target)
    } else if (session.position() == from) {
      updater.saveCurrentPosition()
    }
    val speed = position.speed
    if (speed != null && !edits.speedChanged) {
      if (coordinator.hasCommand(book.id, CommandEffect.Speed)) {
        updater.saveSpeed(book.id, book.content.playbackSpeed)
      } else {
        session.applySpeed(speed)
      }
    }
    return result
  }

  private suspend fun saveLoaded(
    position: RemotePosition,
    edits: LocalChanges,
  ): RemotePositionResult {
    val request = currentCoroutineContext()
    var result = RemotePositionResult.Retry
    // order: Cancellation after a commit must not leave the player at the previous position.
    withContext(NonCancellable) {
      bookRepository.updateBook(position.book.id) { current ->
        request.ensureActive()
        if (coordinator.hasCommand(position.book.id, CommandEffect.Speed)) edits.speedChanged = true
        val proposal = if (edits.speedChanged) position.copy(speed = null) else position
        result =
          proposal.check(
            current,
            blocked = edits.positionChanged || coordinator.conflictsWith(proposal),
          )
        if (result == RemotePositionResult.Applied) proposal.applyTo(current) else current
      }
    }
    return result
  }
}
