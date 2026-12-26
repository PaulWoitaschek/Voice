package voice.core.sleeptimer

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.builtins.serializer
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
internal class FadeOutStore(store: Store<Duration>) : Store<Duration> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      fileName = "fadeOut",
      defaultValue = 10.seconds,
      serializer = Duration.serializer(),
    ),
  )
}
