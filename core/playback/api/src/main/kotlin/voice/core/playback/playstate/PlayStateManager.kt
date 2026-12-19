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

  val isPlaying: StateFlow<Boolean>
    field = MutableStateFlow(false)

  fun updatePlayback(playState: PlayState, isPlaying: Boolean) {
    this.isPlaying.value = isPlaying
    this.playState = playState
  }

  val playStateFlow: StateFlow<PlayState>
    field = MutableStateFlow<PlayState>(PlayState.Paused)

  var playState: PlayState
    set(value) {
      playStateFlow.value = value
    }
    get() = playStateFlow.value

  sealed interface PlayState {
    data class Playing(val bookId: BookId) : PlayState

    data object Paused : PlayState
  }
}
