package voice.features.playbackScreen

import androidx.compose.runtime.Immutable
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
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
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class PlayerTimesStore(setting: Setting<PlayerTimes>) : Setting<PlayerTimes> by setting {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(
      serializer = PlayerTimes.serializer(),
      defaultValue = PlayerTimes(),
      fileName = "playerTimes",
    ),
  )
}
