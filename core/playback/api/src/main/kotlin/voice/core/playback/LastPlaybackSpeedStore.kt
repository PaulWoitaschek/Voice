package voice.core.playback

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.builtins.serializer
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class LastPlaybackSpeedStore(setting: Setting<Float>) : Setting<Float> by setting {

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
