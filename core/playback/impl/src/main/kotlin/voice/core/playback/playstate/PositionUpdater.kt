package voice.core.playback.playstate

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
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
import voice.core.playback.CommandEffect
import voice.core.playback.PlaybackCoordinator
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
  private var applying = false
  private var ignoredPosition: PlaybackPosition? = null
  private var changes = LocalChanges()

  internal class LocalChanges {
    @Volatile var positionChanged = false
    @Volatile var speedChanged = false
  }

  internal fun localCommand() {
    if (applying) return
    changes.positionChanged = true
    ignoredPosition = null
  }

  internal fun speedChanged() {
    changes.speedChanged = true
  }

  internal fun trackChanges(): LocalChanges {
    ignoredPosition = player?.playbackPosition()
    changes = LocalChanges()
    return changes
  }

  internal fun saveCurrentPosition() {
    ignoredPosition = null
    flushPosition()
  }

  internal fun saveSpeed(bookId: BookId, speed: Float) {
    updateBook(bookId, CommandEffect.Speed) { it.copy(playbackSpeed = speed) }
  }

  internal fun applySavedPosition(seek: () -> Unit) {
    applying = true
    try {
      seek()
      ignoredPosition = player?.playbackPosition()
    } finally {
      applying = false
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
    if (applying) return null
    val position = player?.playbackPosition() ?: return null
    if (position == ignoredPosition) return null
    // order: A final save during a reset would restore the old place after the service stops.
    if (coordinator.hasCommand(position.bookId, CommandEffect.Reset)) return null
    localCommand()
    val (bookId, chapterId, positionInChapter) = position
    val at = Clock.System.now()
    return updateBook(bookId, CommandEffect.Position) { content ->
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
  internal fun updateBook(
    bookId: BookId,
    effect: CommandEffect,
    update: (BookContent) -> BookContent,
  ): Job {
    val repo = bookRepo
    return coordinator.save(bookId, effect) {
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
    localCommand()
    coordinator.onMediaItemChanged(null)
    player?.removeListener(this)
    player = null
    updateJob?.cancel()
  }
}
