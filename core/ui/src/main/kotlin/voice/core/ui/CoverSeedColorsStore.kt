package voice.core.ui

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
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
