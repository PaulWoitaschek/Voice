package voice.features.playbackScreen

import androidx.compose.runtime.Immutable
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.Serializable
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@Immutable
@Serializable
data class PlayerTimes(
  val bookTimeListened: Boolean = false,
  val bookRealTimeLeft: Boolean = false,
  val seekBarLength: Boolean = false,
)

@SingleIn(AppScope::class)
class PlayerTimesStore(store: Setting<PlayerTimes>) : Setting<PlayerTimes> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(PlayerTimes.serializer(), PlayerTimes(), "playerTimes"),
  )
}
