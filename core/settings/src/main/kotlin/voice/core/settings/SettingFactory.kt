package voice.core.settings

import android.app.Application
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.datastore.core.DataMigration
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import voice.core.datastore.DurationInSecondsSerializer
import voice.core.datastore.PrefsDataMigration
import voice.core.datastore.VoiceDataStoreFactory
import voice.core.datastore.secondsPrefsDataMigration

@Inject
@SingleIn(AppScope::class)
class SettingFactory(
  private val scope: CoroutineScope,
  private val application: Application,
  private val sharedPreferences: Lazy<SharedPreferences>,
  json: Json,
) {
  private val stores = VoiceDataStoreFactory(json, application)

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
        migrations = listOf(secondsPrefsDataMigration(sharedPreferences, legacyKey)),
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
      PrefsDataMigration(sharedPreferences, legacyKey) {
        convert(sharedPreferences.value.getString(legacyKey, null))
      }
    return stores
      .create(serializer, defaultValue, fileName, listOf(migration))
      .loadSetting(scope, defaultValue)
  }

  fun <T : Any> fromLegacyBoolean(
    serializer: KSerializer<T>,
    defaultValue: T,
    fileName: String,
    legacyKey: String,
    convert: (Boolean) -> T,
  ): Setting<T> {
    val file by lazy { File(application.filesDir, "datastore/$legacyKey") }
    val migration =
      object : DataMigration<T> {
        override suspend fun shouldMigrate(currentData: T) =
          file.exists() || sharedPreferences.value.contains(legacyKey)

        override suspend fun migrate(currentData: T): T {
          val old =
            when {
              file.exists() -> file.readText().trim().toBooleanStrictOrNull()
              sharedPreferences.value.contains(legacyKey) ->
                sharedPreferences.value.getBoolean(legacyKey, false)
              else -> null
            }
          return old?.let(convert) ?: currentData
        }

        override suspend fun cleanUp() {
          val _ = file.delete()
          sharedPreferences.value.edit { remove(legacyKey) }
        }
      }
    return stores
      .create(serializer, defaultValue, fileName, listOf(migration))
      .loadSetting(scope, defaultValue)
  }
}
