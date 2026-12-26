package voice.core.playback

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import voice.core.initializer.AppInitializer

@Inject
@ContributesIntoSet(AppScope::class)
class PlaybackIntervalInitializer(
  private val scope: CoroutineScope,
  private val seekTime: SeekTimeStore,
  private val autoRewind: AutoRewindAmountStore,
) : AppInitializer {
  override fun onAppStart(application: Application) {
    scope.launch { seekTime.load() }
    scope.launch { autoRewind.load() }
  }
}
