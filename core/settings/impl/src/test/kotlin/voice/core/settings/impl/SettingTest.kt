package voice.core.settings.impl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@RunWith(AndroidJUnit4::class)
class SettingTest {
  private val application: Application = ApplicationProvider.getApplicationContext()
  private val factory: SettingFactory = DataStoreSettingFactory(Json.Default, application)

  @Test
  fun `updates wait for each other and use the latest value`() = runTest {
    for (setting in listOf(Setting(0), factory.int("counter", 0))) {
      val started = CompletableDeferred<Unit>()
      val resume = CompletableDeferred<Unit>()
      val first = async {
        setting.updateData {
          started.complete(Unit)
          resume.await()
          it + 1
        }
      }
      started.await()
      val second = async { setting.updateData { it + 1 } }
      runCurrent()
      assertFalse(second.isCompleted)
      resume.complete(Unit)
      assertEquals(1, first.await())
      assertEquals(2, second.await())
      assertEquals(2, setting.data.first())
    }
    assertEquals("2", application.filesDir.resolve("datastore/counter").readText())
  }

  @Test
  fun `a failed change keeps the last value and a later change can clear it`() = runTest {
    val saved = factory.create(String.serializer().nullable, null, "selection")
    for (setting in listOf(Setting<String?>(null), saved)) {
      assertNull(setting.data.first())
      assertEquals("book", setting.updateData { "book" })
      assertFailsWith<IOException> {
        val _ = setting.updateData { throw IOException() }
      }
      assertEquals("book", setting.data.first())
      assertNull(setting.updateData { null })
      assertNull(setting.data.first())
    }
    assertEquals("null", application.filesDir.resolve("datastore/selection").readText())
  }

  @Test
  fun `a damaged custom JSON file reports a read failure and keeps its contents`() = runTest {
    val file = application.filesDir.resolve("example.json")
    file.writeText("broken")
    var fileRequested = false
    val setting =
      factory.createJson(Int.serializer(), 0, Json.Default) {
        fileRequested = true
        file
      }

    val data = setting.data
    assertFalse(fileRequested)
    assertFailsWith<IOException> {
      val _ = data.first()
    }
    assertEquals("broken", file.readText())
  }
}
