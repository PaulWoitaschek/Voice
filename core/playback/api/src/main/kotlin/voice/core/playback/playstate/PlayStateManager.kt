package voice.core.playback.playstate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import voice.core.data.BookId

@SingleIn(AppScope::class)
@Inject
class PlayStateManager {

  val playStateFlow: StateFlow<PlayState>
    field = MutableStateFlow<PlayState>(PlayState.Paused)

  val isAudioPlaying: StateFlow<Boolean>
    field = MutableStateFlow(false)

  var playState: PlayState
    set(value) {
      isAudioPlaying.value = value is PlayState.Playing
      playStateFlow.value = value
    }
    get() = playStateFlow.value

  fun onPlaybackInterrupted(bookId: BookId) {
    isAudioPlaying.value = false
    playStateFlow.value = PlayState.Playing(bookId)
  }

  sealed interface PlayState {
    data class Playing(val bookId: BookId) : PlayState

    data object Paused : PlayState
  }
}
