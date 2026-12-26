package voice.core.datastore

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.settings.DurationInSecondsSerializer

@RunWith(AndroidJUnit4::class)
class DataMigrationTests {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val sharedPreferences: SharedPreferences =
    application.getSharedPreferences("de.ph1b.audiobook_preferences", Context.MODE_PRIVATE)
  private val factory = StoreFactory(Json { ignoreUnknownKeys = true }, application)

  @Test
  fun `secondsPrefsDataMigration migrates and cleans up arbitrary key`() = runTest {
    sharedPreferences.edit {
      clear()
      putInt("TEST_INT_KEY", 123)
    }
    val store =
      factory.create(
        serializer = DurationInSecondsSerializer,
        fileName = "testSeconds",
        defaultValue = Duration.ZERO,
        migration = secondsPrefsDataMigration(lazyOf(sharedPreferences), "TEST_INT_KEY"),
      )
    assertEquals(expected = 123.seconds, actual = store.data.first())
    assertEquals(expected = false, actual = sharedPreferences.contains("TEST_INT_KEY"))
  }

  @Test
  fun `a legacy file takes priority over preferences and migration removes both`() = runTest {
    val file = legacyBooleanFile(" false\n")

    assertEquals("off", migrateBoolean())
    assertEquals(false, file.exists())
    assertEquals(false, sharedPreferences.contains("legacy"))
  }

  @Test
  fun `an invalid legacy file keeps the current value even if preferences exist`() = runTest {
    val file = legacyBooleanFile("invalid")
    File(application.filesDir, "datastore/option").writeText("\"current\"")

    assertEquals("current", migrateBoolean())
    assertEquals(false, file.exists())
    assertEquals(false, sharedPreferences.contains("legacy"))
  }

  private fun legacyBooleanFile(content: String): File {
    sharedPreferences.edit { putBoolean("legacy", true) }
    val file = File(application.filesDir, "datastore/legacy")
    val _ = file.parentFile!!.mkdirs()
    file.writeText(content)
    return file
  }

  private suspend fun migrateBoolean(): String {
    val store =
      factory.create(
        serializer = String.serializer(),
        fileName = "option",
        defaultValue = "default",
        migration =
          legacyBooleanMigration(application, "legacy", lazyOf(sharedPreferences)) { _, enabled ->
            if (enabled) "on" else "off"
          },
      )
    return store.data.first()
  }
}
