package voice.core.settings

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.datastore.StoreFactory

@RunWith(AndroidJUnit4::class)
class PlaybackSettingMigrationTest {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val sharedPreferences: SharedPreferences =
    application.getSharedPreferences("prefs", Context.MODE_PRIVATE)
  private val stores = StoreFactory(Json.Default, application)
  private val TestScope.factory
    get() = SettingFactory(backgroundScope, application, lazyOf(sharedPreferences), stores)

  @Test
  fun `existing files keep their names and values in seconds`() = runTest {
    val directory =
      File(application.filesDir, "datastore").apply {
        val _ = mkdirs()
      }
    val skip = File(directory, "seekTime")
    val rewind = File(directory, "autoRewind")
    skip.writeText("13")
    rewind.writeText("0")

    val seekTime = FileSeekTimeSetting(factory)
    val autoRewind = FileAutoRewindSetting(factory)
    assertEquals(13.seconds, seekTime.await())
    assertEquals(0.seconds, autoRewind.await())
  }

  @Test
  fun `an unreadable skip interval leaves the saved rewind interval available`() = runTest {
    val directory =
      File(application.filesDir, "datastore").apply {
        val _ = mkdirs()
      }
    File(directory, "seekTime").writeText("invalid")
    File(directory, "autoRewind").writeText("6")

    val seekTime = FileSeekTimeSetting(factory)
    val autoRewind = FileAutoRewindSetting(factory)
    assertEquals(20.seconds, seekTime.await())
    assertEquals(6.seconds, autoRewind.await())
    assertEquals("invalid", File(directory, "seekTime").readText())
  }

  @Test
  fun `seekTime migrates from SharedPreferences and cleans up`() = runTest {
    sharedPreferences.edit { putInt("SEEK_TIME", 15) }

    assertEquals(
      expected = 15.seconds,
      actual = FileSeekTimeSetting(factory).await(),
    )
    assertEquals(expected = false, actual = sharedPreferences.contains("SEEK_TIME"))
  }

  @Test
  fun `autoRewind migrates from SharedPreferences and cleans up`() = runTest {
    sharedPreferences.edit { putInt("AUTO_REWIND", 5) }

    assertEquals(
      expected = 5.seconds,
      actual = FileAutoRewindSetting(factory).await(),
    )
    assertEquals(expected = false, actual = sharedPreferences.contains("AUTO_REWIND"))
  }

  @Test
  fun `defaults are used when SharedPreferences empty`() = runTest {
    val seekTime = FileSeekTimeSetting(factory)
    val autoRewind = FileAutoRewindSetting(factory)
    assertEquals(20.seconds, seekTime.await())
    assertEquals(2.seconds, autoRewind.await())
  }

  @Test
  fun `both settings migrate together without swapping their values`() = runTest {
    sharedPreferences.edit {
      putInt("SEEK_TIME", 15)
      putInt("AUTO_REWIND", 5)
    }
    val seekTime = FileSeekTimeSetting(factory)
    val autoRewind = FileAutoRewindSetting(factory)
    assertEquals(15.seconds, seekTime.await())
    assertEquals(5.seconds, autoRewind.await())
    assertEquals(false, sharedPreferences.contains("SEEK_TIME"))
    assertEquals(false, sharedPreferences.contains("AUTO_REWIND"))
  }

  @Test
  fun `migration is skipped when unrelated key present`() = runTest {
    sharedPreferences.edit { putInt("OTHER_KEY", 50) }

    assertEquals(
      expected = 20.seconds,
      actual = FileSeekTimeSetting(factory).await(),
    )
    assertEquals(expected = true, actual = sharedPreferences.contains("OTHER_KEY"))
  }
}
