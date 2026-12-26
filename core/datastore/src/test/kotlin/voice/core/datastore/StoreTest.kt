package voice.core.datastore

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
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

@RunWith(AndroidJUnit4::class)
class StoreTest {
  private val application: Application = ApplicationProvider.getApplicationContext()
  private val factory = StoreFactory(Json.Default, application)

  @Test
  fun `a second update reads the result of a suspended update`() = runTest {
    val store = factory.int("counter", 0)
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
    assertEquals("2", File(application.filesDir, "datastore/counter").readText())
  }

  @Test
  fun `a failed update keeps a nullable selection and allows another write`() = runTest {
    val store = factory.create(String.serializer().nullable, null, "selection")
    assertNull(store.data.first())
    assertEquals("first", store.updateData { "first" })
    assertFailsWith<IOException> {
      val _ = store.updateData { throw IOException() }
    }
    assertEquals("first", store.data.first())
    assertNull(store.updateData { null })
    assertEquals("null", File(application.filesDir, "datastore/selection").readText())
  }

  @Test
  fun `a damaged JSON file reports a read failure and keeps its contents`() = runTest {
    val file = File(application.filesDir, "damaged.json")
    file.writeText("broken")
    val store = jsonFileStore(Int.serializer(), 0, Json.Default) { file }
    assertFailsWith<IOException> {
      val _ = store.data.first()
    }
    assertEquals("broken", file.readText())
  }
}
