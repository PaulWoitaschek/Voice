package voice.core.playback

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class AutoRewindAmountStore(setting: Setting<Duration>) : Setting<Duration> by setting {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.seconds("autoRewind", 2.seconds, "AUTO_REWIND"),
  )
}
