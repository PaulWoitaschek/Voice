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
import voice.core.data.Book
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
  Speed,
  Settings,
}

@SingleIn(AppScope::class)
@Inject
class PlaybackCoordinator(private val state: PlayStateManager) {
  private val scope = MainScope()
  private val writes = ConcurrentHashMap<BookId, Job>()
  private val remoteWrite = Mutex()

  private sealed class Operation(val id: BookId, val effect: CommandEffect) {
    fun changesPositionOf(bookId: BookId) = id == bookId && effect == CommandEffect.Position
  }

  private class Command(id: BookId, effect: CommandEffect, val job: Job?) : Operation(id, effect)

  private class Reset(id: BookId) : Operation(id, CommandEffect.Position)

  private class Write(id: BookId, effect: CommandEffect) : Operation(id, effect) {
    var superseded = false
  }

  private val operations = CopyOnWriteArrayList<Operation>()
  private val loading = CopyOnWriteArrayList<BookId>()
  @Volatile private var loaded: MediaId? = null
  internal var session: ActivePlayback? = null

  internal suspend fun command(
    bookId: BookId,
    effect: CommandEffect,
    controllerJob: Job? = null,
    action: suspend () -> Unit,
  ) {
    val command = Command(bookId, effect, controllerJob)
    if (controllerJob != null && operations.any { it is Reset && command.changesPositionOf(it.id) })
      return
    track(command, action)
  }

  private suspend fun track(operation: Operation, action: suspend () -> Unit) {
    operations += operation
    try {
      action()
    } finally {
      operations -= operation
    }
  }

  internal fun hasCommand(bookId: BookId, effect: CommandEffect): Boolean = operations.any {
    it.id == bookId && it.effect == effect
  }

  internal fun conflictsWith(position: RemotePosition): Boolean = operations.any {
    it.effect.conflictsWith(position, it.id)
  }

  internal suspend fun reset(
    bookId: BookId,
    save: suspend () -> Boolean,
    read: suspend () -> Book?,
  ) {
    for (command in operations) {
      if (command is Command && command.changesPositionOf(bookId)) command.job?.cancel()
    }
    enqueue(Reset(bookId)) {
        if (!save()) return@enqueue
        val book = if (session?.position()?.bookId == bookId) read() else null
        // order: Until the player moves, even a new reading still reports the old position.
        for (write in operations) {
          if (write is Write && write.changesPositionOf(bookId)) write.superseded = true
        }
        if (book != null) session?.resetIfLoaded(book)
      }
      .join()
  }

  internal fun save(bookId: BookId, effect: CommandEffect, write: suspend () -> Unit): Job {
    val pending = Write(bookId, effect)
    return enqueue(pending) {
      if (!pending.superseded) write()
    }
  }

  private fun enqueue(operation: Operation, write: suspend () -> Unit): Job =
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      // order: Register before a seek callback returns, even if the position did not change.
      val job = coroutineContext.job
      val previous = writes.put(operation.id, job)
      try {
        track(operation) {
          previous?.join()
          write()
        }
      } finally {
        writes.remove(operation.id, job)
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
