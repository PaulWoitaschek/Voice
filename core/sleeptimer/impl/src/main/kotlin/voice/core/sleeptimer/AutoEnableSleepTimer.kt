package voice.core.sleeptimer

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.toJavaInstant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import voice.core.initializer.AppInitializer
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.playstate.PlayStateManager.PlayState.Playing
import voice.core.settings.SleepTimerPreference
import voice.core.settings.SleepTimerPreferenceSetting

@ContributesIntoSet(AppScope::class)
class AutoEnableSleepTimer(
  private val sleepTimerPreferenceSetting: SleepTimerPreferenceSetting,
  private val playStateManager: PlayStateManager,
  private val sleepTimer: SleepTimer,
  private val clock: Clock,
  private val zone: () -> ZoneId,
  private val scope: CoroutineScope,
) : AppInitializer {

  override fun onAppStart(application: Application) {
    playStateManager.playStateFlow
      // product: only a start, and not another book that plays right away
      .map { it is Playing }
      .distinctUntilChanged()
      .filter { it }
      .onEach {
        val autoSleepTimerPreference = sleepTimerPreferenceSetting.await()
        if (
          shouldEnableSleepTimer(
            autoSleepTimer = autoSleepTimerPreference,
            sleepTimerActive = sleepTimer.state.value.enabled,
          )
        ) {
          sleepTimer.enable(SleepTimerMode.TimedWithDefault)
        }
      }
      .launchIn(scope)
  }

  private fun shouldEnableSleepTimer(
    autoSleepTimer: SleepTimerPreference,
    sleepTimerActive: Boolean,
  ): Boolean {
    return autoSleepTimer.autoSleepTimerEnabled &&
      !sleepTimerActive &&
      isTimeInRange(
        currentTime = clock.now().toJavaInstant().atZone(zone()).toLocalTime(),
        startTime = autoSleepTimer.autoSleepStartTime,
        endTime = autoSleepTimer.autoSleepEndTime,
      )
  }
}
