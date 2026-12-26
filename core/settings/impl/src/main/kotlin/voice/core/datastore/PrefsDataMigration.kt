package voice.core.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal fun <T> prefsDataMigration(
  sharedPreferences: Lazy<SharedPreferences>,
  key: String,
  read: (SharedPreferences) -> T,
): StoreMigration<T> =
  StoreMigration(
    shouldMigrate = { sharedPreferences.value.contains(key) },
    migrate = { read(sharedPreferences.value) },
    cleanUp = { sharedPreferences.value.edit { remove(key) } },
  )

internal fun secondsPrefsDataMigration(
  sharedPreferences: Lazy<SharedPreferences>,
  key: String,
): StoreMigration<Duration> =
  prefsDataMigration(sharedPreferences, key) { it.getInt(key, 0).seconds }

internal fun <T> legacyBooleanMigration(
  context: Context,
  key: String,
  sharedPreferences: Lazy<SharedPreferences>?,
  convert: (T, Boolean) -> T,
): StoreMigration<T> {
  val file by lazy { File(context.filesDir, "datastore/$key") }
  return StoreMigration(
    shouldMigrate = { file.exists() || sharedPreferences?.value?.contains(key) == true },
    migrate = { current ->
      val old =
        when {
          file.exists() -> file.readText().trim().toBooleanStrictOrNull()
          sharedPreferences?.value?.contains(key) == true ->
            sharedPreferences.value.getBoolean(key, false)
          else -> null
        }
      if (old == null) current else convert(current, old)
    },
    cleanUp = {
      val _ = file.delete()
      sharedPreferences?.value?.edit { remove(key) }
    },
  )
}
