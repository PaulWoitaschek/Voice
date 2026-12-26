package voice.core.playback

import android.content.SharedPreferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import voice.core.store.DurationInSecondsSerializer
import voice.core.store.Store
import voice.core.store.StoreFactory
import voice.core.store.secondsPrefsDataMigration

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class SeekTimeStore(store: Store<Duration>) : Store<Duration> by store {

  @Inject
  constructor(
    factory: StoreFactory,
    sharedPreferences: SharedPreferences,
  ) : this(
    factory.create(
      serializer = DurationInSecondsSerializer,
      fileName = "seekTime",
      defaultValue = 20.seconds,
      useDefaultOnReadFailure = true,
      migrations = listOf(secondsPrefsDataMigration(sharedPreferences, "SEEK_TIME")),
    ),
  )
}
