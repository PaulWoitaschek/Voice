package voice.features.playbackScreen.batteryOptimization

import android.os.Build
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import voice.core.settings.AmountOfBatteryOptimizationRequestedStore

@Inject
class BatteryOptimization(
  private val isIgnoringBatteryOptimizations: IsIgnoringBatteryOptimizations,
  private val amountOfBatteryOptimizationsRequested: AmountOfBatteryOptimizationRequestedStore,
) {

  suspend fun shouldRequest(): Boolean =
    when {
      isIgnoringBatteryOptimizations() -> false
      Build.MANUFACTURER.equals("Google", ignoreCase = true) -> false
      else -> amountOfBatteryOptimizationsRequested.data.first() <= 3
    }

  suspend fun onBatteryOptimizationsRequested() {
    amountOfBatteryOptimizationsRequested.recordRequest()
  }
}
