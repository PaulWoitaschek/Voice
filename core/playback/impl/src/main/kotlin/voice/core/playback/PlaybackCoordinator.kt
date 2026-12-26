package voice.core.playback

import androidx.media3.common.MediaItem
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.session.ActivePlayback
import voice.core.playback.session.MediaId
import voice.core.playback.session.bookId
import voice.core.playback.session.realChapterId
import voice.core.playback.session.toMediaIdOrNull

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class PlaybackCoordinator(
  private val state: PlayStateManager,
  private val history: ListeningHistoryRecorder,
) : FileChangePlayback {
  internal val order = PlaybackOrder(MainScope())
  private val remoteWrite = Mutex()
  private val loading = CopyOnWriteArrayList<BookId>()
  @Volatile private var loaded: MediaId? = null
  internal var session: ActivePlayback? = null

  override suspend fun changeFiles(
    ids: Set<BookId>,
    save: suspend () -> Boolean,
  ): FileChangeResult =
    withContext(Dispatchers.Main.immediate) {
      for (id in ids) order.awaitPositionSave(id)
      remoteWrite.withLock {
        fun blocked() = ids.any(::busy) || session?.playingOrSeeking(ids) == true
        if (blocked()) return@withLock FileChangeResult.Deferred
        val id = loaded?.bookId
        if (id == null || id !in ids) {
          if (!save()) return@withLock FileChangeResult.Rejected
          history.clearJumpFor(ids)
          return@withLock FileChangeResult.Saved
        }
        val active = session ?: return@withLock FileChangeResult.Deferred
        if (active.position()?.bookId != id) return@withLock FileChangeResult.Deferred
        if (!active.positionUpdater.flushForFileChange()) return@withLock FileChangeResult.Rejected
        if (blocked() || session !== active || active.position()?.bookId != id)
          return@withLock FileChangeResult.Deferred

        // order: Position callbacks from the old playlist must wait for the outcome of the write.
        order.duringFileChange(id) {
          withContext(NonCancellable) {
            val saved =
              active.player.replaceFiles(id) {
                if (!save()) return@replaceFiles false
                history.clearJumpFor(ids)
                order.discardReadings(id)
                true
              }
            if (saved) FileChangeResult.Saved else FileChangeResult.Rejected
          }
        }
      }
    }

  internal suspend fun <T> writeRemotePositions(write: suspend () -> T): T = remoteWrite.withLock {
    write()
  }

  internal suspend fun <T> loadBook(bookId: BookId, load: suspend () -> T): T {
    remoteWrite.withLock { loading += bookId }
    try {
      order.awaitPositionSave(bookId)
      session?.player?.prepareIntervals()
      return load()
    } finally {
      loading -= bookId
    }
  }

  internal fun onMediaItemChanged(item: MediaItem?) {
    loaded = item?.mediaId?.toMediaIdOrNull()
  }

  internal fun busy(id: BookId): Boolean =
    id in loading ||
      state.playState == PlayStateManager.PlayState.Playing(id) ||
      order.hasPositionChange(id)

  internal fun loadedOrBusy(book: BookContent): Boolean {
    val chapter = loaded
    return busy(book.id) || (chapter?.bookId == book.id && chapter.realChapterId in book.chapters)
  }
}
