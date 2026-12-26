package voice.core.featureflag

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory

@SingleIn(AppScope::class)
class FeatureFlagOverridesStore(store: Store<Map<String, FeatureFlagOverride>>) :
  Store<Map<String, FeatureFlagOverride>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(String.serializer(), FeatureFlagOverride.serializer()),
      defaultValue = emptyMap(),
      fileName = "featureFlagOverrides",
    ),
  )
}
