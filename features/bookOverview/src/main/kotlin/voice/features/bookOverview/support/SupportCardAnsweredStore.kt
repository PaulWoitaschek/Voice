package voice.features.bookOverview.support

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class SupportCardAnsweredStore(store: Store<Boolean>) : Store<Boolean> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.boolean("supportCardAnswered", defaultValue = false),
  )
}
