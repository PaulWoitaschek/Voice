package voice.core.store.impl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.store.Store
import voice.core.store.StoreFactory

@RunWith(AndroidJUnit4::class)
class StoreTest {
  private val application: Application = ApplicationProvider.getApplicationContext()
  private val factory: StoreFactory = AndroidXStoreFactory(Json.Default, application)

  private fun savedCounter(name: String): Store<Int> {
    val file = application.filesDir.resolve("datastore/$name")
    file.parentFile!!.mkdirs()
    file.writeText("17")
    return factory.int(name, 0)
  }

  @Test
  fun `the first read returns the saved value and a change takes effect immediately`() = runTest {
    val store = savedCounter("saved")
    assertEquals(17, store.value)
    store.data.test {
      assertEquals(17, awaitItem())
      store.updateData { it + 1 }
      assertEquals(18, store.value)
      assertEquals(18, awaitItem())
    }
  }

  @Test
  fun `the first button press can finish while preload waits to resume on the same thread`() =
    runTest {
      val file = application.filesDir.resolve("skip.json")
      file.writeText("17")
      val started = CompletableDeferred<Unit>()
      val release = CountDownLatch(1)
      val serializer =
        object : KSerializer<Int> by Int.serializer() {
          override fun deserialize(decoder: Decoder): Int {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            return decoder.decodeInt()
          }
        }
      val store = factory.createJson(serializer, 0, Json.Default) { file }
      val preload = async { store.data.first() }
      started.await()

      release.countDown()
      val read = CompletableFuture.supplyAsync { store.value }
      assertEquals(17, read.get(5, TimeUnit.SECONDS))
      runBlocking { store.updateData { 18 } }
      assertEquals(18, preload.await())
      assertEquals(18, store.value)
      assertEquals("18", file.readText())
    }

  @Test
  fun `closing the screen during a write keeps the confirmed value`() = runTest {
    lateinit var saving: Job
    val serializer =
      object : KSerializer<Int> by Int.serializer() {
        override fun serialize(encoder: Encoder, value: Int) {
          encoder.encodeInt(value)
          saving.cancel()
        }
      }
    val store = factory.create(serializer, 0, "cancel")
    var returned = false
    saving = launch {
      store.updateData { 17 }
      returned = true
    }
    saving.join()

    assertTrue(saving.isCancelled)
    assertFalse(returned)
    assertEquals(17, store.value)
    assertEquals(17, store.data.first())
    assertEquals("17", application.filesDir.resolve("datastore/cancel").readText())
  }

  @Test
  fun `a failed write does not restart a cancelled caller`() = runTest {
    lateinit var saving: Job
    val serializer =
      object : KSerializer<Int> by Int.serializer() {
        override fun serialize(encoder: Encoder, value: Int) {
          saving.cancel()
          throw IOException()
        }
      }
    val store = factory.create(serializer, 0, "cancelFailedWrite")
    saving = launch { store.updateData { 17 } }
    saving.join()

    assertTrue(saving.isCancelled)
    assertEquals(0, store.value)
  }

  @Test
  fun `cancelling a pending change leaves the previous value available`() = runTest {
    val store = savedCounter("pending")
    val started = CompletableDeferred<Unit>()
    val saving = launch {
      store.updateData {
        started.complete(Unit)
        awaitCancellation()
      }
    }
    started.await()
    saving.cancelAndJoin()

    assertEquals(17, store.value)
    assertEquals(18, store.updateData { it + 1 })
  }

  @Test
  fun `a failed first change keeps the saved value`() = runTest {
    val store = savedCounter("failed")
    assertFailsWith<IOException> {
      val _ = store.updateData { throw IOException() }
    }
    assertEquals(17, store.value)
    assertEquals(17, store.data.first())
  }

  @Test
  fun `two changes before the first read finishes keep their order`() = runTest {
    val store = savedCounter("ordered")
    val first = async { store.updateData { 30 } }
    val second = async { store.updateData { it + 1 } }

    assertEquals(30, first.await())
    assertEquals(31, second.await())
    assertEquals(31, store.value)
  }

  @Test
  fun `updates wait for each other while reads return the last saved value`() = runTest {
    for (store in listOf(Store(17), savedCounter("counter"))) {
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
      try {
        val read = CompletableFuture.supplyAsync { store.value }
        assertEquals(17, read.get(5, TimeUnit.SECONDS))
      } finally {
        resume.complete(Unit)
      }
      assertEquals(18, first.await())
      assertEquals(19, second.await())
      assertEquals(19, store.value)
      assertEquals(19, store.data.first())
    }
    assertEquals("19", application.filesDir.resolve("datastore/counter").readText())
  }

  @Test
  fun `a failed change keeps the last value and a later change can clear it`() = runTest {
    val file = application.filesDir.resolve("datastore/selection")
    file.parentFile!!.mkdirs()
    file.writeText("null")
    val saved = factory.create(String.serializer().nullable, "default", "selection")
    for (store in listOf(Store<String?>(null), saved)) {
      assertNull(store.value)
      assertNull(store.data.first())
      assertEquals("book", store.updateData { "book" })
      assertEquals("book", store.value)
      assertFailsWith<IOException> {
        val _ = store.updateData { throw IOException() }
      }
      assertEquals("book", store.value)
      assertEquals("book", store.data.first())
      assertNull(store.updateData { null })
      assertNull(store.value)
      assertNull(store.data.first())
    }
    assertEquals("null", file.readText())
  }

  @Test
  fun `a damaged custom JSON file reports a read failure and can recover`() = runTest {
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
    file.writeText("17")
    assertEquals(17, data.first())
    assertEquals(17, store.value)
  }
}
