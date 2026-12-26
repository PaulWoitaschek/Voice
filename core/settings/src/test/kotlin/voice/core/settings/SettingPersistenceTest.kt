package voice.core.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.datastore.DurationInSecondsSerializer
import voice.core.datastore.VoiceDataStoreFactory

@RunWith(AndroidJUnit4::class)
class SettingPersistenceTest {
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
