package voice.core.data.supporter

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory

@SingleIn(AppScope::class)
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
