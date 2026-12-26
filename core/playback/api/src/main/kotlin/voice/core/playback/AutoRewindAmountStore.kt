package voice.core.playback

import android.content.SharedPreferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import voice.core.store.DurationInSecondsSerializer
import voice.core.store.Store
import voice.core.store.StoreFactory
import voice.core.store.secondsPrefsDataMigration

@SingleIn(AppScope::class)
class AutoRewindAmountStore(store: Store<Duration>) : Store<Duration> by store {

  @Inject
  constructor(
    factory: StoreFactory,
    sharedPreferences: SharedPreferences,
  ) : this(
    factory.create(
      serializer = DurationInSecondsSerializer,
      fileName = "autoRewind",
      defaultValue = 2.seconds,
      migrations = listOf(secondsPrefsDataMigration(sharedPreferences, "AUTO_REWIND")),
    ),
  )
}
