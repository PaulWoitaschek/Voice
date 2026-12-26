package voice.core.playback

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.builtins.serializer
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class LastPlaybackSpeedStore(store: Store<Float>) : Store<Float> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = Float.serializer(),
      defaultValue = 1F,
      fileName = "lastPlaybackSpeed",
    ),
  )
}
