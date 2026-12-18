package voice.features.freeBooks

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class SampleState {
  Stopped,
  Loading,
  Playing,
}

// platform: Media3 wants each call to its player on the main thread
interface SamplePlayer {

  val state: StateFlow<SampleState>

  fun play(url: String)

  fun stop()
}

@ContributesBinding(AppScope::class)
@Inject
class ExoSamplePlayer(private val context: Context) : SamplePlayer {

  private val _state = MutableStateFlow(SampleState.Stopped)
  override val state: StateFlow<SampleState>
    get() = _state

  private var player: ExoPlayer? = null

  private val listener =
    object : Player.Listener {

      override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
          Player.STATE_BUFFERING -> _state.value = SampleState.Loading
          Player.STATE_READY -> _state.value = SampleState.Playing
          Player.STATE_ENDED -> stop()
          Player.STATE_IDLE -> {}
        }
      }

      // platform: the player pauses itself when another app or the book of the listener plays
      override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
      ) {
        if (!playWhenReady) stop()
      }

      override fun onPlayerError(error: PlaybackException) {
        stop()
      }
    }

  override fun play(url: String) {
    stop()
    val audioAttributes =
      AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
        .setUsage(C.USAGE_MEDIA)
        .build()
    _state.value = SampleState.Loading
    player =
      ExoPlayer.Builder(context)
        // platform: taking the audio focus pauses the book that plays
        .setAudioAttributes(audioAttributes, true)
        .setHandleAudioBecomingNoisy(true)
        .build()
        .also { player ->
          player.addListener(listener)
          player.setMediaItem(MediaItem.fromUri(url))
          player.playWhenReady = true
          player.prepare()
        }
  }

  override fun stop() {
    player?.let { player ->
      player.removeListener(listener)
      player.release()
    }
    player = null
    _state.value = SampleState.Stopped
  }
}
