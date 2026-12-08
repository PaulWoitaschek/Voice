package voice.features.playbackScreen

import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.Serializable
import voice.core.datastore.VoiceDataStoreFactory

@Immutable
@Serializable
data class PlayerTimes(
  val bookTimeListened: Boolean = false,
  val bookRealTimeLeft: Boolean = false,
  val seekBarLength: Boolean = false,
)

@SingleIn(AppScope::class)
class PlayerTimesStore(store: DataStore<PlayerTimes>) : DataStore<PlayerTimes> by store {

  @Inject
  constructor(
    factory: VoiceDataStoreFactory,
  ) : this(
    factory.create(PlayerTimes.serializer(), PlayerTimes(), "playerTimes"),
  )
}
