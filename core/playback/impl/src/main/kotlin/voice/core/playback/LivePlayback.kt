package voice.core.playback

import androidx.media3.common.Player
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import voice.core.data.BookId
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition

internal class LivePlayback : Player.Listener {
  private val observers = mutableSetOf<() -> Unit>()
  private var player: Player? = null
    set(value) {
      if (observers.isNotEmpty()) field?.removeListener(this)
      field = value
      if (observers.isNotEmpty()) value?.addListener(this)
      notifyObservers()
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

  fun observe(bookId: BookId?): Flow<LivePlaybackState?> = callbackFlow {
    var ticks: Job? = null
    val update = {
      ticks?.cancel()
      ticks = launch {
        while (true) {
          val state = player?.livePlaybackStateSnapshot(bookId)
          trySend(state)
          if (state?.isPlaying != true) break
          delay(250.milliseconds)
        }
      }
    }

    if (observers.isEmpty()) player?.addListener(this@LivePlayback)
    observers += update
    update()
    awaitClose {
      ticks?.cancel()
      observers -= update
      if (observers.isEmpty()) player?.removeListener(this@LivePlayback)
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
      notifyObservers()
  }

  private fun notifyObservers() {
    observers.toList().forEach { it() }
  }
}
