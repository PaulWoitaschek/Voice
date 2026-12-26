package voice.core.playback

import android.content.SharedPreferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import voice.core.settings.DurationInSecondsSerializer
import voice.core.settings.Setting
import voice.core.settings.SettingFactory
import voice.core.settings.secondsPrefsDataMigration

@SingleIn(AppScope::class)
class SeekTimeStore(store: Setting<Duration>) : Setting<Duration> by store {

  @Inject
  constructor(
    factory: SettingFactory,
    sharedPreferences: SharedPreferences,
  ) : this(
    factory.create(
      serializer = DurationInSecondsSerializer,
      fileName = "seekTime",
      defaultValue = 20.seconds,
      migrations = listOf(secondsPrefsDataMigration(sharedPreferences, "SEEK_TIME")),
    ),
  )
}
