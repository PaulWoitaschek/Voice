package voice.features.playbackScreen.batteryOptimization

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import voice.core.store.Store

class BatteryOptimizationTest {

  @Test
  fun `requests at most three times`() = runTest {
    val batteryOptimization =
      BatteryOptimization(
        isIgnoringBatteryOptimizations = { false },
        amountOfBatteryOptimizationsRequested = AmountOfBatteryOptimizationRequestedStore(Store(0)),
      )

    assertTrue(batteryOptimization.shouldRequest())

    batteryOptimization.onBatteryOptimizationsRequested()
    assertTrue(batteryOptimization.shouldRequest())

    batteryOptimization.onBatteryOptimizationsRequested()
    assertTrue(batteryOptimization.shouldRequest())

    batteryOptimization.onBatteryOptimizationsRequested()
    assertTrue(batteryOptimization.shouldRequest())

    batteryOptimization.onBatteryOptimizationsRequested()
    assertFalse(batteryOptimization.shouldRequest())
  }

  @Test
  fun `does not request when optimizations are ignored`() = runTest {
    val batteryOptimization =
      BatteryOptimization(
        isIgnoringBatteryOptimizations = { true },
        amountOfBatteryOptimizationsRequested = AmountOfBatteryOptimizationRequestedStore(Store(0)),
      )

    assertFalse(batteryOptimization.shouldRequest())
  }
}
