package voice.core.playback

import androidx.media3.common.Player
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import voice.core.data.BookId
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition

internal class LivePlayback : Player.Listener {
  private val changes =
    MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private val observing: Boolean
    get() = changes.subscriptionCount.value > 0

  private var player: Player? = null
    set(value) {
      if (observing) field?.removeListener(this)
      field = value
      if (observing) value?.addListener(this)
      changes.tryEmit(Unit)
    }

  val attached: Boolean
    get() = player != null

  fun attach(player: Player) {
    this.player = player
  }

  fun detach(player: Player) {
    if (this.player === player) this.player = null
  }

  fun position(): PlaybackPosition? = player?.playbackPosition()

  suspend fun snapshot(bookId: BookId?): LivePlaybackState? =
    withContext(Dispatchers.Main.immediate) { player?.livePlaybackStateSnapshot(bookId) }

  fun observe(bookId: BookId?): Flow<LivePlaybackState?> =
    changes
      .onSubscription {
        if (changes.subscriptionCount.value == 1) player?.addListener(this@LivePlayback)
        emit(Unit)
      }
      .onCompletion { if (!observing) player?.removeListener(this@LivePlayback) }
      .transformLatest {
        while (true) {
          val state = player?.livePlaybackStateSnapshot(bookId)
          emit(state)
          if (state?.isPlaying != true) break
          delay(250.milliseconds)
        }
      }
      .conflate()
      .flowOn(Dispatchers.Main.immediate)

  override fun onEvents(player: Player, events: Player.Events) {
    if (
      this.player === player &&
        events.containsAny(
          Player.EVENT_IS_PLAYING_CHANGED,
          Player.EVENT_PLAY_WHEN_READY_CHANGED,
          Player.EVENT_MEDIA_ITEM_TRANSITION,
          Player.EVENT_PLAYBACK_STATE_CHANGED,
          Player.EVENT_POSITION_DISCONTINUITY,
          Player.EVENT_PLAYER_ERROR,
          Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
        )
    )
      changes.tryEmit(Unit)
  }
}
