package voice.core.playback.playstate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import voice.core.playback.playstate.PlayStateManager.PlayState

@SingleIn(AppScope::class)
@Inject
class PlayStateSource {
  internal val state = MutableStateFlow<PlayState>(PlayState.Paused)
}

@BindingContainer
@ContributesTo(AppScope::class)
object PlayStateModule {
  @Provides
  @SingleIn(AppScope::class)
  fun playStateManager(source: PlayStateSource): PlayStateManager =
    PlayStateManager(source.state.asStateFlow())
}
