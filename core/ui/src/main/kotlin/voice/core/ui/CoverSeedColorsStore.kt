package voice.core.ui

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory

@SingleIn(AppScope::class)
class CoverSeedColorsStore(store: Store<Map<String, Int>>) : Store<Map<String, Int>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(String.serializer(), Int.serializer()),
      defaultValue = emptyMap(),
      fileName = "coverSeedColors",
    ),
  )
}
