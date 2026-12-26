package voice.features.playbackScreen.batteryOptimization

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class AmountOfBatteryOptimizationRequestedStore(store: Store<Int>) : Store<Int> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.int("amountOfBatteryOptimizationsRequestedStore", 0),
  )
}
