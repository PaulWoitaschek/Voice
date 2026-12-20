package voice.core.playback

import androidx.media3.common.MediaItem
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.playback.history.playbackPosition
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.session.RemotePlayback
import voice.core.playback.session.bookId
import voice.core.playback.session.currentBookId
import voice.core.playback.session.realChapterId
import voice.core.playback.session.toMediaIdOrNull

enum class RemoteSeek {
  Rejected,
  StoreOnly,
  Applied,
}

@SingleIn(AppScope::class)
@Inject
class PlaybackCoordinator(private val state: PlayStateManager) {
  private val scope = MainScope()
  private val writes = ConcurrentHashMap<BookId, Job>()
  private val remoteWrite = Mutex()
  private val loading = CopyOnWriteArrayList<BookId>()
  @Volatile private var loaded: LoadedChapter? = null
  internal var session: RemotePlayback? = null

  internal fun save(bookId: BookId, write: suspend () -> Unit): Job =
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      // order: Register before a seek callback returns, even if the position did not change.
      val job = coroutineContext.job
      val previous = writes.put(bookId, job)
      try {
        previous?.join()
        write()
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
    val id = item?.mediaId?.toMediaIdOrNull()
    val book = id?.bookId
    val chapter = id?.realChapterId
    loaded = if (book != null && chapter != null) LoadedChapter(book, chapter) else null
  }

  private fun busy(id: BookId): Boolean =
    writes.containsKey(id) ||
      id in loading ||
      state.playState == PlayStateManager.PlayState.Playing(id)

  internal fun canApplyRemotePosition(
    original: BookContent,
    current: BookContent,
    storeOnly: Boolean = false,
  ): Boolean {
    val chapter = loaded
    return !(storeOnly &&
      chapter?.bookId == original.id &&
      chapter.chapterId in current.chapters) &&
      !busy(original.id) &&
      current.currentChapter == original.currentChapter &&
      current.positionInChapter == original.positionInChapter &&
      current.lastPlayedAt == original.lastPlayedAt
  }

  suspend fun applyRemotePosition(position: RemotePosition): RemoteSeek =
    withContext(Dispatchers.Main.immediate) {
      val session = session ?: return@withContext RemoteSeek.StoreOnly
      importPosition(session, position)
    }

  private suspend fun importPosition(
    session: RemotePlayback,
    position: RemotePosition,
  ): RemoteSeek {
    val player = session.player
    val book = position.book
    val speed = position.speed
    if (player.currentBookId() != book.id) return RemoteSeek.StoreOnly
    if (busy(book.id) || session.connection.inUse || player.pendingSeeks > 0)
      return RemoteSeek.Rejected
    val controller = session.connection.connected
    val from = player.playbackPosition()
    if (from == null || from.bookId != book.id || from.chapterId !in book.content.chapters)
      return RemoteSeek.StoreOnly
    // order: A local command can reach the player or the controller first.
    if (
      controller != null &&
        (controller.playbackFacts().wantsPlayback || controller.playbackPosition() != from)
    )
      return RemoteSeek.Rejected
    val facts = player.playbackFacts()
    if (facts.wantsPlayback) return RemoteSeek.Rejected
    val pending =
      session.positionUpdater.pendingPosition(from)?.takeIf {
        it.check(book.content, this) == RemotePositionResult.Applied
      }
    if (speed != null) {
      val previousSpeed = book.content.playbackSpeed
      if (
        player.playbackParameters.speed != previousSpeed ||
          (controller != null && controller.playbackParameters.speed != previousSpeed)
      )
        return RemoteSeek.Rejected
    }
    // mirror: The last mark in [Chapter.chapterMarks] ends 1 ms before the file ends.
    if (
      pending == null &&
        (from.chapterId != book.content.currentChapter ||
          abs(from.time - book.content.positionInChapter) > 1)
    )
      return RemoteSeek.Rejected

    val retry =
      pending?.chapterId == position.chapterId &&
        pending.positionInChapter == position.positionInChapter
    val proposal = if (retry && pending.speed == null) position.copy(speed = null) else position
    return session.seek(proposal, from, facts.needsPreparation, retry)
  }

  private data class LoadedChapter(val bookId: BookId, val chapterId: ChapterId)
}
