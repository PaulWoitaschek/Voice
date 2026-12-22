package voice.core.playback.playstate

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import voice.core.data.store.CurrentBookStore
import voice.core.playback.playbackFacts
import voice.core.playback.session.currentBookId

@Inject
class PlayStateDelegatingListener(
  private val source: PlayStateSource,
  private val currentBookStore: CurrentBookStore,
  private val scope: CoroutineScope,
) : Player.Listener {
  private lateinit var player: Player

  fun attachTo(player: Player) {
    this.player = player
    player.addListener(this)
    updatePlayState()
  }

  override fun onPlaybackStateChanged(playbackState: Int) {
    updatePlayState()
  }

  override fun onPlayWhenReadyChanged(
    playWhenReady: Boolean,
    reason: Int,
  ) {
    updatePlayState()
  }

  override fun onMediaItemTransition(
    mediaItem: MediaItem?,
    reason: Int,
  ) {
    updatePlayState()
  }

  private fun updatePlayState() {
    val bookId = player.currentBookId()
    val playState =
      if (bookId != null && player.playbackFacts().wantsPlayback) {
        PlayStateManager.PlayState.Playing(bookId)
      } else {
        PlayStateManager.PlayState.Paused
      }
    if (playState is PlayStateManager.PlayState.Playing && playState != source.state.value) {
      // platform: a headset can resume a different book from the one on screen.
      scope.launch { currentBookStore.selectPlaying(playState.bookId) }
    }
    source.state.value = playState
  }
}
