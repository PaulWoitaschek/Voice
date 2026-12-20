package voice.core.playback.playstate

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.playback.RemotePosition
import voice.core.playback.RemotePositionResult
import voice.core.playback.RemoteSeek
import voice.core.playback.applyTo
import voice.core.playback.check
import voice.core.playback.di.PlaybackScope
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition

@Inject
@SingleIn(PlaybackScope::class)
class PositionUpdater(
  private val bookRepo: BookRepository,
  private val scope: CoroutineScope,
  private val playStateManager: PlayStateManager,
) : Player.Listener {

  private var player: Player? = null
  private var updateJob: Job? = null
  private var seeking = false
  @Volatile private var remote: RemoteJump? = null
  internal var localCommands = 0L
    private set

  private class RemoteJump(val proposal: RemotePosition, val actual: PlaybackPosition) {
    var saved = false
    @Volatile var speedChanged = false
  }

  internal fun localCommand() {
    if (seeking) return
    localCommands++
    remote = null
  }

  internal fun speedChanged() {
    localCommands++
    remote?.speedChanged = true
  }

  internal fun pendingPosition(current: PlaybackPosition): RemotePosition? =
    remote?.takeIf { !it.saved && it.actual == current }?.proposal

  internal suspend fun applyRemotePosition(position: RemotePosition, seek: () -> Unit): RemoteSeek {
    val target = PlaybackPosition(position.book.id, position.chapterId, position.positionInChapter)
    seeking = true
    try {
      seek()
    } finally {
      seeking = false
    }
    val actual = player?.playbackPosition() ?: return RemoteSeek.Rejected
    if (
      actual.bookId != target.bookId ||
        actual.chapterId != target.chapterId ||
        abs(actual.time - target.time) > 1
    )
      return RemoteSeek.Rejected

    // order: Media3 can report the same jump again after the write.
    val jump = RemoteJump(position, actual)
    remote = jump
    return save(jump)
  }

  private suspend fun save(jump: RemoteJump): RemoteSeek {
    // guard: The repository write must finish while service shutdown blocks Main.
    val saved =
      withContext(Dispatchers.IO) {
        var applied = false
        bookRepo.updateBook(jump.actual.bookId) { content ->
          val position = if (jump.speedChanged) jump.proposal.copy(speed = null) else jump.proposal
          if (
            remote === jump &&
              position.check(content, playStateManager) == RemotePositionResult.Applied
          ) {
            applied = true
            position.applyTo(content)
          } else content
        }
        applied
      }
    jump.saved = saved
    return if (saved) RemoteSeek.Applied else RemoteSeek.Rejected
  }

  fun attachTo(player: Player) {
    this.player?.removeListener(this)
    this.player = player
    playStateManager.onMediaItemChanged(player.currentMediaItem)
    player.addListener(this)

    updateJob = scope.launch {
      playStateManager.playStateFlow
        .map { it is PlayStateManager.PlayState.Playing }
        .distinctUntilChanged()
        .collectLatest { playing ->
          if (playing) {
            while (true) {
              delay(30.seconds)
              flushPositionNow()
            }
          }
        }
    }
  }

  override fun onPositionDiscontinuity(
    oldPosition: Player.PositionInfo,
    newPosition: Player.PositionInfo,
    reason: Int,
  ) {
    flushPosition()
  }

  override fun onPlayWhenReadyChanged(
    playWhenReady: Boolean,
    reason: Int,
  ) {
    flushPosition()
  }

  override fun onPlaybackStateChanged(playbackState: Int) {
    if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
      flushPosition()
    }
  }

  override fun onMediaItemTransition(
    mediaItem: MediaItem?,
    reason: Int,
  ) {
    playStateManager.onMediaItemChanged(mediaItem)
    flushPosition()
  }

  private fun flushPosition() {
    if (seeking) return
    scope.launch {
      flushPositionNow()
    }
  }

  suspend fun flushPositionNow() {
    val position = player?.playbackPosition() ?: return
    if (position == remote?.actual) return
    remote = null
    val (bookId, chapterId, positionInChapter) = position
    bookRepo.updateBook(bookId) { content ->
      if (chapterId in content.chapters) {
        content.copy(
          currentChapter = chapterId,
          positionInChapter = positionInChapter,
          lastPlayedAt = Clock.System.now(),
        )
      } else {
        Logger.v("Media item not in the current book")
        content
      }
    }
  }

  fun release() {
    remote = null
    playStateManager.onMediaItemChanged(null)
    player?.removeListener(this)
    updateJob?.cancel()
  }
}
