package voice.features.playbackScreen

import androidx.compose.runtime.Immutable
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.Serializable
import voice.core.store.Store
import voice.core.store.StoreFactory

@Immutable
@Serializable
data class PlayerTimes(
  val bookTimeListened: Boolean = false,
  val bookRealTimeLeft: Boolean = false,
  val seekBarLength: Boolean = false,
)

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class PlayerTimesStore(store: Store<PlayerTimes>) : Store<PlayerTimes> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(PlayerTimes.serializer(), PlayerTimes(), "playerTimes"),
  )
}
