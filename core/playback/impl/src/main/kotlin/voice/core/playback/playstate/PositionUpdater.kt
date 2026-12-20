package voice.core.playback.playstate

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.RemotePosition
import voice.core.playback.RemotePositionResult
import voice.core.playback.RemoteSeek
import voice.core.playback.applyTo
import voice.core.playback.check
import voice.core.playback.di.PlaybackScope
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.saveProgress

@Inject
@SingleIn(PlaybackScope::class)
class PositionUpdater(
  private val bookRepo: BookRepository,
  private val scope: CoroutineScope,
  private val playStateManager: PlayStateManager,
  private val coordinator: PlaybackCoordinator,
) : Player.Listener {

  private var player: Player? = null
  private var updateJob: Job? = null
  private var seeking = false
  @Volatile private var remote: RemoteJump? = null

  @Volatile private var speedVersion = 0

  private inner class RemoteJump(val proposal: RemotePosition, val actual: PlaybackPosition) {
    private val initialSpeedVersion = speedVersion
    var saved = false

    val position: RemotePosition
      get() = if (speedVersion == initialSpeedVersion) proposal else proposal.copy(speed = null)
  }

  internal fun localCommand() {
    if (seeking) return
    remote = null
  }

  internal fun speedChanged() {
    speedVersion++
  }

  internal fun pendingPosition(current: PlaybackPosition): RemotePosition? =
    remote?.takeIf { !it.saved && it.actual == current }?.position

  internal suspend fun applyRemotePosition(position: RemotePosition, seek: () -> Unit): RemoteSeek {
    val target = PlaybackPosition(position.book.id, position.chapterId, position.positionInChapter)
    val from = player?.playbackPosition() ?: return RemoteSeek.Rejected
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
    var applied = false
    bookRepo.updateBook(jump.actual.bookId) { content ->
      val proposal = jump.position
      if (remote === jump && proposal.check(content) == RemotePositionResult.Applied) {
        applied = true
        proposal.applyTo(content)
      } else content
    }
    jump.saved = applied
    if (applied) {
      jump.position.speed?.let { speed ->
        if (player?.playbackPosition()?.bookId == actual.bookId) player?.setPlaybackSpeed(speed)
      }
      return RemoteSeek.Applied
    }
    if (remote === jump && player?.playbackPosition() == actual) {
      remote = null
      restore(from)
    }
    return RemoteSeek.Rejected
  }

  private fun restore(from: PlaybackPosition) {
    val player = player ?: return
    val index =
      (0 until player.mediaItemCount).firstOrNull {
        player.playbackPosition(it, 0)?.chapterId == from.chapterId
      } ?: return
    seeking = true
    try {
      player.seekTo(index, from.time)
    } finally {
      seeking = false
    }
  }

  fun attachTo(player: Player) {
    this.player?.removeListener(this)
    this.player = player
    coordinator.onMediaItemChanged(player.currentMediaItem)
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
    coordinator.onMediaItemChanged(mediaItem)
    flushPosition()
  }

  @IgnorableReturnValue
  private fun flushPosition(): Job? {
    if (seeking) return null
    val position = player?.playbackPosition() ?: return null
    if (position == remote?.actual) return null
    remote = null
    val (bookId, chapterId, positionInChapter) = position
    val at = Clock.System.now()
    return updateBook(bookId) { content ->
      if (chapterId in content.chapters) {
        content.copy(
          currentChapter = chapterId,
          positionInChapter = positionInChapter,
          lastPlayedAt = at,
        )
      } else {
        Logger.v("Media item not in the current book")
        content
      }
    }
  }

  @IgnorableReturnValue
  internal fun updateBook(bookId: BookId, update: (BookContent) -> BookContent): Job {
    val repo = bookRepo
    return coordinator.save(bookId) {
      val _ = saveProgress { repo.updateBook(bookId, update) }
    }
  }

  suspend fun flushPositionNow() {
    flushPosition()?.join()
  }

  fun saveAndRelease() {
    flushPosition()
    release()
  }

  internal fun release() {
    remote = null
    coordinator.onMediaItemChanged(null)
    player?.removeListener(this)
    player = null
    updateJob?.cancel()
  }
}
