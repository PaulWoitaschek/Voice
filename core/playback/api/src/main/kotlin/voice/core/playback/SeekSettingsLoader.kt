package voice.core.playback

import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import voice.core.datastore.DurationInSecondsSerializer
import voice.core.datastore.Setting
import voice.core.datastore.VoiceDataStoreFactory
import voice.core.datastore.loadSetting
import voice.core.datastore.secondsPrefsDataMigration

class SeekSettings(val seekTime: Setting<Duration>, val autoRewind: Setting<Duration>)

@SingleIn(AppScope::class)
class SeekSettingsLoader(
  scope: CoroutineScope,
  seekTime: DataStore<Duration>,
  autoRewind: DataStore<Duration>,
) {
  @Inject
  constructor(
    scope: CoroutineScope,
    factory: VoiceDataStoreFactory,
    sharedPreferences: SharedPreferences,
  ) : this(
    scope,
    factory.create(
      serializer = DurationInSecondsSerializer,
      fileName = "seekTime",
      defaultValue = defaultSkip,
      migrations = listOf(secondsPrefsDataMigration(sharedPreferences, "SEEK_TIME")),
    ),
    factory.create(
      serializer = DurationInSecondsSerializer,
      fileName = "autoRewind",
      defaultValue = defaultRewind,
      migrations = listOf(secondsPrefsDataMigration(sharedPreferences, "AUTO_REWIND")),
    ),
  )

  val state: StateFlow<SeekSettings?>
    field = MutableStateFlow<SeekSettings?>(null)

  init {
    scope.launch {
      val skip = async { seekTime.loadSetting(scope, defaultSkip) }
      val rewind = autoRewind.loadSetting(scope, defaultRewind)
      state.value = SeekSettings(skip.await(), rewind)
    }
  }

  suspend fun await(): SeekSettings = state.value ?: state.filterNotNull().first()
}

private val defaultSkip = 20.seconds
private val defaultRewind = 2.seconds
