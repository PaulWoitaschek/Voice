package voice.core.playback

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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.datastore.DurationInSecondsSerializer
import voice.core.datastore.VoiceDataStoreFactory

@RunWith(AndroidJUnit4::class)
class PlaybackStoreMigrationTest {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val sharedPreferences: SharedPreferences =
    application.getSharedPreferences("prefs", Context.MODE_PRIVATE)
  private val factory = VoiceDataStoreFactory(Json.Default, application)

  private suspend fun TestScope.load() =
    SeekSettingsLoader(backgroundScope, factory, sharedPreferences).await()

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

    val settings = load()
    assertEquals(13.seconds, settings.seekTime.value)
    assertEquals(0.seconds, settings.autoRewind.value)
  }

  @Test
  fun `edits write whole seconds to the existing files`() = runTest {
    val skip = factory.create(DurationInSecondsSerializer, 20.seconds, "seekTime")
    val rewind = factory.create(DurationInSecondsSerializer, 2.seconds, "autoRewind")
    val settings = SeekSettingsLoader(backgroundScope, skip, rewind).await()
    settings.seekTime.value = 37.seconds
    settings.autoRewind.value = 0.seconds

    val _ = skip.data.first { it == 37.seconds }
    val _ = rewind.data.first { it == 0.seconds }
    assertEquals("37", File(application.filesDir, "datastore/seekTime").readText())
    assertEquals("0", File(application.filesDir, "datastore/autoRewind").readText())
  }

  @Test
  fun `an unreadable skip interval leaves the saved rewind interval available`() = runTest {
    val directory =
      File(application.filesDir, "datastore").apply {
        val _ = mkdirs()
      }
    File(directory, "seekTime").writeText("invalid")
    File(directory, "autoRewind").writeText("6")

    val settings = load()
    assertEquals(20.seconds, settings.seekTime.value)
    assertEquals(6.seconds, settings.autoRewind.value)
    assertEquals("invalid", File(directory, "seekTime").readText())
  }

  @Test
  fun `seekTime migrates from SharedPreferences and cleans up`() = runTest {
    sharedPreferences.edit { putInt("SEEK_TIME", 15) }

    assertEquals(
      expected = 15.seconds,
      actual = load().seekTime.value,
    )
    assertEquals(expected = false, actual = sharedPreferences.contains("SEEK_TIME"))
  }

  @Test
  fun `autoRewind migrates from SharedPreferences and cleans up`() = runTest {
    sharedPreferences.edit { putInt("AUTO_REWIND", 5) }

    assertEquals(
      expected = 5.seconds,
      actual = load().autoRewind.value,
    )
    assertEquals(expected = false, actual = sharedPreferences.contains("AUTO_REWIND"))
  }

  @Test
  fun `defaults are used when SharedPreferences empty`() = runTest {
    val settings = load()
    assertEquals(20.seconds, settings.seekTime.value)
    assertEquals(2.seconds, settings.autoRewind.value)
  }

  @Test
  fun `both settings migrate together without swapping their values`() = runTest {
    sharedPreferences.edit {
      putInt("SEEK_TIME", 15)
      putInt("AUTO_REWIND", 5)
    }
    val settings = load()
    assertEquals(15.seconds, settings.seekTime.value)
    assertEquals(5.seconds, settings.autoRewind.value)
    assertEquals(false, sharedPreferences.contains("SEEK_TIME"))
    assertEquals(false, sharedPreferences.contains("AUTO_REWIND"))
  }

  @Test
  fun `migration is skipped when unrelated key present`() = runTest {
    sharedPreferences.edit { putInt("OTHER_KEY", 50) }

    assertEquals(
      expected = 20.seconds,
      actual = load().seekTime.value,
    )
    assertEquals(expected = true, actual = sharedPreferences.contains("OTHER_KEY"))
  }
}
