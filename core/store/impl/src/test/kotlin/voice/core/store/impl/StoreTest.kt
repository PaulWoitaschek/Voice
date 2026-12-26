package voice.core.store.impl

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
import voice.core.store.Store
import voice.core.store.StoreFactory

@RunWith(AndroidJUnit4::class)
class StoreTest {
  private val application: Application = ApplicationProvider.getApplicationContext()
  private val factory: StoreFactory = AndroidXStoreFactory(Json.Default, application)

  @Test
  fun `updates wait for each other and use the latest value`() = runTest {
    for (store in listOf(Store(0), factory.int("counter", 0))) {
      val started = CompletableDeferred<Unit>()
      val resume = CompletableDeferred<Unit>()
      val first = async {
        store.updateData {
          started.complete(Unit)
          resume.await()
          it + 1
        }
      }
      started.await()
      val second = async { store.updateData { it + 1 } }
      runCurrent()
      assertFalse(second.isCompleted)
      resume.complete(Unit)
      assertEquals(1, first.await())
      assertEquals(2, second.await())
      assertEquals(2, store.data.first())
    }
    assertEquals("2", application.filesDir.resolve("datastore/counter").readText())
  }

  @Test
  fun `a failed change keeps the last value and a later change can clear it`() = runTest {
    val saved = factory.create(String.serializer().nullable, null, "selection")
    for (store in listOf(Store<String?>(null), saved)) {
      assertNull(store.data.first())
      assertEquals("book", store.updateData { "book" })
      assertFailsWith<IOException> {
        val _ = store.updateData { throw IOException() }
      }
      assertEquals("book", store.data.first())
      assertNull(store.updateData { null })
      assertNull(store.data.first())
    }
    assertEquals("null", application.filesDir.resolve("datastore/selection").readText())
  }

  @Test
  fun `a damaged custom JSON file reports a read failure and keeps its contents`() = runTest {
    val file = application.filesDir.resolve("example.json")
    file.writeText("broken")
    var fileRequested = false
    val store =
      factory.createJson(Int.serializer(), 0, Json.Default) {
        fileRequested = true
        file
      }

    val data = store.data
    assertFalse(fileRequested)
    assertFailsWith<IOException> {
      val _ = data.first()
    }
    assertEquals("broken", file.readText())
  }
}
