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

private val defaultInterval = 20.seconds

@SingleIn(AppScope::class)
class SeekTimeStore(store: Store<Duration>) : PlaybackIntervalStore(store, defaultInterval) {

  @Inject
  constructor(
    factory: StoreFactory,
    sharedPreferences: SharedPreferences,
  ) : this(
    factory.create(
      serializer = DurationInSecondsSerializer,
      fileName = "seekTime",
      defaultValue = defaultInterval,
      migrations = listOf(secondsPrefsDataMigration(sharedPreferences, "SEEK_TIME")),
    ),
  )
}
