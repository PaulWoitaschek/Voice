package voice.core.playback.playstate

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import voice.core.data.BookId

class PlayStateManager(
  val playStateFlow: StateFlow<PlayState> = MutableStateFlow(PlayState.Paused).asStateFlow(),
) {

  val playState: PlayState
    get() = playStateFlow.value

  sealed interface PlayState {
    data class Playing(val bookId: BookId) : PlayState

    data object Paused : PlayState
  }
}
