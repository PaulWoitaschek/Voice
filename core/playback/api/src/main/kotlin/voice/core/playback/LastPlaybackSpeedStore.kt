package voice.core.playback

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.serializer
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
class LastPlaybackSpeedStore(store: Setting<Float>) : Setting<Float> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(
      serializer = Float.serializer(),
      defaultValue = 1F,
      fileName = "lastPlaybackSpeed",
    ),
  )
}
