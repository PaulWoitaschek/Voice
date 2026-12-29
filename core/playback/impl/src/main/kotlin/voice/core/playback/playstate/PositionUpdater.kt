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
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.ReadingProgress
import voice.core.data.repo.BookRepository
import voice.core.data.withProgress
import voice.core.logging.api.Logger
import voice.core.playback.CommandEffect
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.di.PlaybackScope
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.needsDefaultSpeed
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
  private var skipEnd: PlaybackPosition? = null
  private var unsaved: PositionWrite? = null
  internal var pendingDefaultSpeed: LastPlaybackSpeedStore? = null

  internal class PositionWrite(
    val position: PlaybackPosition,
    val update: (BookContent) -> BookContent,
  )

  @Volatile private var positionChanged = false

  internal fun blocksImport(id: BookId) = positionChanged || coordinator.order.hasPositionChange(id)

  internal fun localCommand() {
    if (applying) return
    positionChanged = true
    ignoredPosition = null
  }

  internal fun localSeek(skipEnd: PlaybackPosition?) {
    localCommand()
    this.skipEnd = skipEnd
  }

  internal fun trackPositionChanges() {
    ignoredPosition = player?.playbackPosition()
    positionChanged = false
  }

  internal fun saveCurrentPosition() {
    ignoredPosition = null
    flushPosition()
  }

  internal inline fun applySavedPosition(seek: () -> Unit) {
    applying = true
    try {
      seek()
      unsaved = null
      skipEnd = null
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
    flushPosition(explicitPosition = reason == Player.DISCONTINUITY_REASON_SEEK)
  }

  override fun onPlayWhenReadyChanged(
    playWhenReady: Boolean,
    reason: Int,
  ) {
    // platform: Media3 can clear the play request after STATE_ENDED already saved the end.
    if (!playWhenReady && player?.playbackState == Player.STATE_ENDED) return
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
    flushPosition(
      explicitPosition =
        reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
          reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
    )
  }

  private fun finishedAt(position: PlaybackPosition): Boolean =
    player?.playbackState == Player.STATE_ENDED || position == skipEnd

  @IgnorableReturnValue
  private fun flushPosition(explicitPosition: Boolean = false): Job? {
    if (applying) return null
    val player = player ?: return null
    val position = player.playbackPosition() ?: return null
    if (position == ignoredPosition) return null
    localCommand()
    if (position != skipEnd) skipEnd = null
    val ended = finishedAt(position)
    val (_, chapterId, positionInChapter) = position
    val at = Clock.System.now()
    val speed = pendingDefaultSpeed?.value
    if (speed != null) {
      pendingDefaultSpeed = null
      player.setPlaybackSpeed(speed)
    }
    val write =
      PositionWrite(position) { content ->
        val index = content.chapters.indexOf(chapterId)
        if (index >= 0) {
          val saved =
            when {
              ended ->
                content.withProgress(
                  ReadingProgress.Finished.afterAppend(content.chapters.getOrNull(index + 1)),
                )
              explicitPosition ||
                (content.status != BookCategory.FINISHED &&
                  (content.currentChapter != chapterId ||
                    content.positionInChapter != positionInChapter)) ->
                content.withProgress(
                  ReadingProgress.InProgress(BookPosition(chapterId, positionInChapter)),
                )
              else -> content
            }
          saved.copy(
            lastPlayedAt = at,
            playbackSpeed =
              if (speed != null && content.needsDefaultSpeed) speed else content.playbackSpeed,
          )
        } else {
          Logger.v("Media item not in the current book")
          content
        }
      }
    unsaved = write
    return save(write)
  }

  private fun save(write: PositionWrite): Job {
    val id = write.position.bookId
    return coordinator.order.save(id, CommandEffect.Position) {
      val saved = saveProgress { bookRepo.updateBook(id, write.update) }
      if (saved != null && unsaved === write) unsaved = null
    }
  }

  internal suspend fun saveForSync(playing: Boolean): Boolean {
    if (playing) {
      flushPositionNow()
    } else {
      val write = unsaved ?: return true
      if (write.position != player?.playbackPosition()) return false
      save(write).join()
    }
    return unsaved == null
  }

  @IgnorableReturnValue
  internal fun updateBook(
    bookId: BookId,
    effect: CommandEffect,
    update: (BookContent) -> BookContent,
  ): Job {
    val repo = bookRepo
    return coordinator.order.save(bookId, effect) {
      val _ = saveProgress { repo.updateBook(bookId, update) }
    }
  }

  suspend fun flushPositionNow() {
    flushPosition()?.join()
  }

  internal suspend fun flushForFileChange(): Boolean {
    val position = player?.playbackPosition() ?: return false
    suspend fun saved(): Boolean {
      val current = bookRepo.get(position.bookId) ?: return false
      if (current.currentChapter.id != position.chapterId) return false
      if (finishedAt(position)) return current.content.status == BookCategory.FINISHED
      return current.positionInChapter == position.time
    }
    if (position == ignoredPosition || saved()) return true
    flushPositionNow()
    return saved()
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
