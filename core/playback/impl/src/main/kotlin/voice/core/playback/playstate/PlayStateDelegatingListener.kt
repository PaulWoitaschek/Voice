package voice.core.playback.playstate

import androidx.media3.common.Player
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import voice.core.data.store.CurrentBookStore
import voice.core.playback.playstate.PlayStateManager.PlayState
import voice.core.playback.session.currentBookId
import voice.core.playback.showsPlayButton

@Inject
class PlayStateDelegatingListener(
  private val playStateManager: PlayStateManager,
  private val currentBookStore: CurrentBookStore,
  private val scope: CoroutineScope,
) : Player.Listener {
  fun attachTo(player: Player) {
    player.addListener(this)
    updatePlayState(player)
  }

  override fun onEvents(
    player: Player,
    events: Player.Events,
  ) {
    if (
      events.containsAny(
        Player.EVENT_PLAYBACK_STATE_CHANGED,
        Player.EVENT_PLAY_WHEN_READY_CHANGED,
        Player.EVENT_IS_PLAYING_CHANGED,
        Player.EVENT_MEDIA_ITEM_TRANSITION,
      )
    ) {
      updatePlayState(player)
    }
  }

  private fun updatePlayState(player: Player) {
    val bookId = player.currentBookId()
    if (bookId == null || player.showsPlayButton()) {
      playStateManager.playState = PlayState.Paused
      return
    }

    val playing = PlayState.Playing(bookId)
    if (playing != playStateManager.playState) {
      // platform: a headset or the notification resumes the book in the player, which can be
      // another one
      scope.launch { currentBookStore.updateData { bookId } }
    }
    if (player.isPlaying) {
      playStateManager.playState = playing
    } else {
      playStateManager.onPlaybackInterrupted(bookId)
    }
  }
}
