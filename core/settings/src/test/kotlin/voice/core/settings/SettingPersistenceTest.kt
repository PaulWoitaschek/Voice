package voice.core.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.common.serialization.LocalTimeSerializer
import voice.core.datastore.DurationInSecondsSerializer
import voice.core.datastore.VoiceDataStoreFactory

@RunWith(AndroidJUnit4::class)
class SettingPersistenceTest {
  @Test
  fun `invalid timer values use defaults without replacing the files`() = runTest {
    val application: Application = ApplicationProvider.getApplicationContext()
    val directory = File(application.filesDir, "datastore")
    val _ = directory.mkdirs()
    val duration = File(directory, "fadeOut")
    val time = File(directory, "timerStart")
    duration.writeText("\"PTxS\"")
    time.writeText("\"25:00\"")
    val factory = VoiceDataStoreFactory(Json.Default, application)
    val fade = factory.create(Duration.serializer(), 10.seconds, "fadeOut")
    val start = factory.create(LocalTimeSerializer, LocalTime.NOON, "timerStart")
    assertEquals(10.seconds, fade.loadSetting(backgroundScope, 10.seconds).await())
    assertEquals(LocalTime.NOON, start.loadSetting(backgroundScope, LocalTime.NOON).await())
    assertEquals("\"PTxS\"", duration.readText())
    assertEquals("\"25:00\"", time.readText())
  }

  @Test
  fun `edits preserve whole seconds in an existing file`() = runTest {
    val application: Application = ApplicationProvider.getApplicationContext()
    val file = File(application.filesDir, "datastore/seekTime")
    val _ = file.parentFile!!.mkdirs()
    file.writeText("13")
    val store =
      VoiceDataStoreFactory(Json.Default, application)
        .create(DurationInSecondsSerializer, 20.seconds, "seekTime")
    val setting = store.loadSetting(backgroundScope, 20.seconds)
    assertEquals(13.seconds, setting.await())
    setting.value = 37.seconds
    val _ = store.data.first { it == 37.seconds }
    // order: DataStore can emit the new value before it renames the file.
    val _ = store.updateData { it }
    assertEquals("37", file.readText())
  }
}
