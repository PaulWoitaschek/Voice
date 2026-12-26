package voice.features.playbackScreen.batteryOptimization

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
class AmountOfBatteryOptimizationRequestedStore(store: Setting<Int>) : Setting<Int> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.int("amountOfBatteryOptimizationsRequestedStore", 0),
  )
}
