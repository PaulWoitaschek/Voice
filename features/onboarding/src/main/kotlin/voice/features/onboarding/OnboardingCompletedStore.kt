package voice.features.onboarding

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory

@SingleIn(AppScope::class)
class OnboardingCompletedStore(store: Store<Boolean>) : Store<Boolean> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.boolean("onboardingCompleted", defaultValue = false),
  )
}
