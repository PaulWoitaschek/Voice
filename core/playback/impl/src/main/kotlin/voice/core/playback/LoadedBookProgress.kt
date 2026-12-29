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

enum class LoadedProgressResult {
  NotLoaded,
  Rejected,
  Saved,
}

@SingleIn(AppScope::class)
@Inject
class LoadedBookProgress(
  private val bookRepository: BookRepository,
  private val coordinator: PlaybackCoordinator,
) {
  suspend fun applyIfLoaded(position: RemotePosition): LoadedProgressResult {
    if (!coordinator.loadedOrBusy(position.book.content)) return LoadedProgressResult.NotLoaded
    return withContext(Dispatchers.Main.immediate) {
      val session = coordinator.session ?: return@withContext LoadedProgressResult.NotLoaded
      applyLoaded(session, position)
    }
  }

  private suspend fun applyLoaded(
    session: ActivePlayback,
    position: RemotePosition,
  ): LoadedProgressResult {
    val book = position.book
    val from = session.position() ?: return LoadedProgressResult.NotLoaded
    if (from.bookId != book.id || from.chapterId !in book.content.chapters)
      return LoadedProgressResult.NotLoaded
    val target = session.target(position) ?: return LoadedProgressResult.Rejected
    if (
      coordinator.busy(book.id) ||
        !position.startsAt(from, session.player.playbackFacts().ended) ||
        !session.readyAt(from, target)
    )
      return LoadedProgressResult.Rejected

    val updater = session.positionUpdater
    updater.trackPositionChanges()
    val defaultSpeed = updater.pendingDefaultSpeed?.value ?: session.player.playbackParameters.speed
    if (saveProgress { saveLoaded(position, updater, defaultSpeed) } != true)
      return LoadedProgressResult.Rejected

    if (coordinator.session !== session || session.position()?.bookId != book.id)
      return LoadedProgressResult.Saved
    if (!updater.blocksImport(book.id) && session.readyAt(from, target)) {
      session.player.applyDefaultSpeed(defaultSpeed)
      session.seek(position, from, target)
    } else if (session.position() == from) {
      updater.saveCurrentPosition()
    }
    return LoadedProgressResult.Saved
  }

  private suspend fun saveLoaded(
    position: RemotePosition,
    updater: PositionUpdater,
    defaultSpeed: Float,
  ): Boolean {
    val request = currentCoroutineContext()
    var saved = false
    // order: Cancellation after a commit must not leave the player at the previous position.
    withContext(NonCancellable) {
      bookRepository.updateBook(position.book.id) { current ->
        request.ensureActive()
        saved = position.canApplyTo(current, blocked = updater.blocksImport(current.id))
        if (saved) position.applyTo(current, defaultSpeed) else current
      }
    }
    return saved
  }
}
