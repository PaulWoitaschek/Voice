package voice.core.sleeptimer

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
class SleepTimerPreferenceStore(store: Setting<SleepTimerPreference>) :
  Setting<SleepTimerPreference> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(
      serializer = SleepTimerPreference.serializer(),
      fileName = "sleepTime3",
      defaultValue = SleepTimerPreference.Default,
    ),
  )
}
