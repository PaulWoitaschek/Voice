package voice.core.datastore

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.datastore.core.DataMigration
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class PrefsDataMigration<T>(
  private val sharedPreferences: Lazy<SharedPreferences>,
  private val key: String,
  private val getFromSharedPreferences: () -> T,
) : DataMigration<T> {
  override suspend fun cleanUp() {
    sharedPreferences.value.edit {
      remove(key)
    }
  }

  override suspend fun migrate(currentData: T): T {
    return getFromSharedPreferences()
  }

  override suspend fun shouldMigrate(currentData: T): Boolean {
    return sharedPreferences.value.contains(key)
  }
}

fun secondsPrefsDataMigration(
  sharedPreferences: Lazy<SharedPreferences>,
  key: String,
): DataMigration<Duration> {
  return PrefsDataMigration(
    sharedPreferences = sharedPreferences,
    key = key,
    getFromSharedPreferences = {
      sharedPreferences.value.getInt(key, 0).seconds
    },
  )
}
