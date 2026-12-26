package voice.core.settings

import android.app.Application
import android.content.SharedPreferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import voice.core.datastore.DurationInSecondsSerializer
import voice.core.datastore.StoreFactory
import voice.core.datastore.legacyBooleanMigration
import voice.core.datastore.prefsDataMigration
import voice.core.datastore.secondsPrefsDataMigration

@Inject
@SingleIn(AppScope::class)
class SettingFactory(
  private val scope: CoroutineScope,
  private val application: Application,
  private val sharedPreferences: Lazy<SharedPreferences>,
  json: Json,
) {
  private val stores = StoreFactory(json, application)

  fun <T : Any> create(
    serializer: KSerializer<T>,
    defaultValue: T,
    fileName: String,
  ): Setting<T> = stores.create(serializer, defaultValue, fileName).loadSetting(scope, defaultValue)

  fun boolean(fileName: String, defaultValue: Boolean): Setting<Boolean> =
    create(Boolean.serializer(), defaultValue, fileName)

  fun seconds(fileName: String, defaultValue: Duration, legacyKey: String): Setting<Duration> =
    stores
      .create(
        DurationInSecondsSerializer,
        defaultValue,
        fileName,
        migration = secondsPrefsDataMigration(sharedPreferences, legacyKey),
      )
      .loadSetting(scope, defaultValue)

  fun <T : Any> fromLegacyString(
    serializer: KSerializer<T>,
    defaultValue: T,
    fileName: String,
    legacyKey: String,
    convert: (String?) -> T,
  ): Setting<T> {
    val migration =
      prefsDataMigration(sharedPreferences, legacyKey) {
        convert(it.getString(legacyKey, null))
      }
    return stores
      .create(serializer, defaultValue, fileName, migration)
      .loadSetting(scope, defaultValue)
  }

  fun <T : Any> fromLegacyBoolean(
    serializer: KSerializer<T>,
    defaultValue: T,
    fileName: String,
    legacyKey: String,
    convert: (Boolean) -> T,
  ): Setting<T> {
    val migration =
      legacyBooleanMigration<T>(application, legacyKey, sharedPreferences) { _, old ->
        convert(old)
      }
    return stores
      .create(serializer, defaultValue, fileName, migration)
      .loadSetting(scope, defaultValue)
  }
}
