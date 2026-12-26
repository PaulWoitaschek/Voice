package voice.core.sleeptimer

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.builtins.serializer
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
internal class FadeOutStore(store: Setting<Duration>) : Setting<Duration> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(
      fileName = "fadeOut",
      defaultValue = 10.seconds,
      serializer = Duration.serializer(),
    ),
  )
}
