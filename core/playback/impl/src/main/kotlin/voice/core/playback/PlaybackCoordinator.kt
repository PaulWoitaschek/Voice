package voice.core.playback

import androidx.media3.common.MediaItem
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.session.ActivePlayback
import voice.core.playback.session.MediaId
import voice.core.playback.session.bookId
import voice.core.playback.session.realChapterId
import voice.core.playback.session.toMediaIdOrNull

internal enum class CommandEffect {
  Position,
  Reset,
  Speed,
  Settings,
}

@SingleIn(AppScope::class)
@Inject
class PlaybackCoordinator(private val state: PlayStateManager) {
  internal val importRetries = ImportRetries()
  private val scope = MainScope()
  private val writes = ConcurrentHashMap<BookId, Job>()
  private val remoteWrite = Mutex()

  private class Command(val id: BookId, val effect: CommandEffect, val controllerJob: Job? = null) {
    var superseded = false
  }

  private val commands = CopyOnWriteArrayList<Command>()
  private val loading = CopyOnWriteArrayList<BookId>()
  @Volatile private var loaded: MediaId? = null
  internal var session: ActivePlayback? = null

  internal suspend fun command(
    bookId: BookId,
    effect: CommandEffect,
    controllerJob: Job? = null,
    action: suspend () -> Unit,
  ) = track(Command(bookId, effect, controllerJob), action)

  private suspend fun track(command: Command, action: suspend () -> Unit) {
    commands += command
    try {
      action()
    } finally {
      commands -= command
    }
  }

  internal fun hasCommand(bookId: BookId, effect: CommandEffect): Boolean = commands.any {
    it.id == bookId && it.effect == effect
  }

  internal fun conflictsWith(position: RemotePosition): Boolean = commands.any {
    it.effect.conflictsWith(position, it.id)
  }

  internal fun positionReset(bookId: BookId) {
    for (command in commands) {
      if (command.id != bookId || command.effect != CommandEffect.Position) continue
      command.controllerJob?.cancel()
      // order: A queued save must still wait its turn so later writes cannot pass it.
      command.superseded = true
    }
  }

  internal fun save(bookId: BookId, effect: CommandEffect, write: suspend () -> Unit): Job =
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      if (effect == CommandEffect.Speed) importRetries.speedChanged(bookId)
      // order: Register before a seek callback returns, even if the position did not change.
      val job = coroutineContext.job
      val previous = writes.put(bookId, job)
      try {
        val command = Command(bookId, effect)
        track(command) {
          previous?.join()
          if (!command.superseded) write()
        }
      } finally {
        writes.remove(bookId, job)
      }
    }

  internal suspend fun <T> writeRemotePositions(write: suspend () -> T): T = remoteWrite.withLock {
    write()
  }

  internal suspend fun <T> loadBook(bookId: BookId, load: suspend () -> T): T {
    remoteWrite.withLock { loading += bookId }
    try {
      writes[bookId]?.join()
      return load()
    } finally {
      loading -= bookId
    }
  }

  internal fun onMediaItemChanged(item: MediaItem?) {
    loaded = item?.mediaId?.toMediaIdOrNull()
  }

  internal fun busy(id: BookId): Boolean =
    id in loading || state.playState == PlayStateManager.PlayState.Playing(id)

  internal fun loadedOrBusy(book: BookContent): Boolean {
    val chapter = loaded
    return busy(book.id) || (chapter?.bookId == book.id && chapter.realChapterId in book.chapters)
  }
}
