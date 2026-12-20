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
import voice.core.playback.session.MediaId
import voice.core.playback.session.RemotePlayback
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
  internal val failedImports = FailedImports()
  private val scope = MainScope()
  private val writes = ConcurrentHashMap<BookId, Job>()
  private val remoteWrite = Mutex()
  private val commands = CopyOnWriteArrayList<Pair<BookId, CommandEffect>>()
  private val loading = CopyOnWriteArrayList<BookId>()
  @Volatile private var loaded: MediaId? = null
  internal var session: RemotePlayback? = null

  internal suspend fun command(bookId: BookId, effect: CommandEffect, action: suspend () -> Unit) {
    val command = bookId to effect
    commands += command
    try {
      action()
    } finally {
      commands -= command
    }
  }

  internal fun hasCommand(bookId: BookId, effect: CommandEffect): Boolean =
    (bookId to effect) in commands

  internal fun conflictsWith(position: RemotePosition): Boolean = commands.any { (id, effect) ->
    effect.conflictsWith(position, id)
  }

  internal fun save(bookId: BookId, effect: CommandEffect, write: suspend () -> Unit): Job =
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      if (effect == CommandEffect.Speed) failedImports.speedChanged(bookId)
      // order: Register before a seek callback returns, even if the position did not change.
      val job = coroutineContext.job
      val previous = writes.put(bookId, job)
      try {
        command(bookId, effect) {
          previous?.join()
          write()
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
