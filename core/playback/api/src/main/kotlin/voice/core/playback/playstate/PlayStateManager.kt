package voice.core.playback.playstate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import voice.core.data.BookContent
import voice.core.data.BookId

@SingleIn(AppScope::class)
@Inject
class PlayStateManager {

  val playStateFlow: StateFlow<PlayState>
    field = MutableStateFlow<PlayState>(PlayState.Paused)

  var playState: PlayState
    set(value) {
      playStateFlow.value = value
    }
    get() = playStateFlow.value

  fun canApplyRemotePosition(original: BookContent, current: BookContent): Boolean =
    playState != PlayState.Playing(original.id) &&
      current.chapters == original.chapters &&
      current.currentChapter == original.currentChapter &&
      current.positionInChapter == original.positionInChapter &&
      current.lastPlayedAt == original.lastPlayedAt

  sealed interface PlayState {
    data class Playing(val bookId: BookId) : PlayState

    data object Paused : PlayState
  }
}
