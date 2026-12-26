package voice.core.playback

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
class LockScreenSliderStore(store: Store<Boolean>) : Store<Boolean> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.boolean("lockScreenSlider", defaultValue = true),
  )
}
