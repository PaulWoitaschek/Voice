package voice.core.settings.impl

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Before
import org.junit.runner.RunWith
import voice.core.settings.DurationInSecondsSerializer
import voice.core.settings.SettingFactory
import voice.core.settings.secondsPrefsDataMigration

@RunWith(AndroidJUnit4::class)
class DataMigrationTests {

  private lateinit var sharedPreferences: SharedPreferences
  private lateinit var factory: SettingFactory

  @Before
  fun setup() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    sharedPreferences =
      context.getSharedPreferences("de.ph1b.audiobook_preferences", Context.MODE_PRIVATE)
    factory = DataStoreSettingFactory(Json { ignoreUnknownKeys = true }, context)
  }

  @Test
  fun `secondsPrefsDataMigration migrates and cleans up arbitrary key`() = runTest {
    sharedPreferences.edit {
      clear()
      putInt("TEST_INT_KEY", 123)
    }
    val dataStore =
      factory.create(
        serializer = DurationInSecondsSerializer,
        fileName = "testSeconds",
        defaultValue = Duration.ZERO,
        migrations = listOf(secondsPrefsDataMigration(sharedPreferences, "TEST_INT_KEY")),
      )
    assertEquals(expected = 123.seconds, actual = dataStore.data.first())
    assertEquals(expected = false, actual = sharedPreferences.contains("TEST_INT_KEY"))
  }
}
