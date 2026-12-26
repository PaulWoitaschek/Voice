package voice.core.data.supporter

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
public class SupporterStatusStore(store: Store<SupporterStatus>) : Store<SupporterStatus> by store {

  @Inject
  public constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = SupporterStatus.serializer(),
      defaultValue = SupporterStatus(),
      fileName = "supporterStatus",
    ),
  )
}
