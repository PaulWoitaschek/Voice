package voice.core.sleeptimer

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.builtins.serializer
import voice.core.store.Store
import voice.core.store.StoreFactory

@BindingContainer
@ContributesTo(AppScope::class)
object FadeOutStoreModule {
  @Provides @IntoSet private fun store(store: FadeOutStore): Store<*> = store
}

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
