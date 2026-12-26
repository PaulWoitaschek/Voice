package voice.features.playbackScreen.batteryOptimization

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import voice.core.settings.AmountOfBatteryOptimizationRequestedStore
import voice.features.playbackScreen.MemoryStore

class BatteryOptimizationTest {

  private val count = MemoryStore(0)
  private val requests = AmountOfBatteryOptimizationRequestedStore(count.data, count::updateData)

  @Test
  fun `requests at most three times`() = runTest {
    val batteryOptimization =
      BatteryOptimization(
        isIgnoringBatteryOptimizations = { false },
        amountOfBatteryOptimizationsRequested = requests,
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
        amountOfBatteryOptimizationsRequested = requests,
      )

    assertFalse(batteryOptimization.shouldRequest())
  }
}
