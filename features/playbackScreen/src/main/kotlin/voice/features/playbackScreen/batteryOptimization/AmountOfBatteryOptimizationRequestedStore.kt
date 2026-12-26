package voice.features.playbackScreen.batteryOptimization

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory

@SingleIn(AppScope::class)
class AmountOfBatteryOptimizationRequestedStore(store: Store<Int>) : Store<Int> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.int("amountOfBatteryOptimizationsRequestedStore", 0),
  )
}
