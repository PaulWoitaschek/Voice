package voice.core.playback

import io.mockk.every
import io.mockk.spyk
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.store.Store

class PlaybackIntervalStoreTest {
  @Test
  fun `a skip immediately after saving uses the new interval`() = runTest {
    val store = SeekTimeStore(Store(20.seconds))
    store.load()
    store.updateData { 17.seconds }
    assertEquals(17.seconds, store.value)
    assertEquals(17.seconds, store.data.first())
  }

  @Test
  fun `a new book can use the confirmed interval while a change is saving`() = runTest {
    val store = SeekTimeStore(Store(17.seconds))
    store.load()
    val save = CompletableDeferred<Duration>()
    val writer = async { store.updateData { save.await() } }
    runCurrent()
    val reader = async {
      store.load()
      store.data.first()
    }
    runCurrent()
    assertTrue(reader.isCompleted)
    assertEquals(17.seconds, reader.await())
    save.complete(10.seconds)
    writer.await()
    assertEquals(10.seconds, store.value)
  }

  @Test
  fun `a failed change leaves the loaded interval in place`() = runTest {
    val store = AutoRewindAmountStore(Store(5.seconds))
    store.load()
    assertFailsWith<IOException> {
      val _ = store.updateData { throw IOException() }
    }
    assertEquals(5.seconds, store.value)
    assertEquals(5.seconds, store.data.first())
  }

  @Test
  fun `two quick changes use the last saved value even if the first one suspends`() = runTest {
    val store = SeekTimeStore(Store(20.seconds))
    val resume = CompletableDeferred<Unit>()
    val first = async {
      store.updateData {
        resume.await()
        it + 1.seconds
      }
    }
    val second = async { store.updateData { it + 1.seconds } }
    runCurrent()
    assertFalse(second.isCompleted)
    resume.complete(Unit)
    assertEquals(21.seconds, first.await())
    assertEquals(22.seconds, second.await())
    assertEquals(22.seconds, store.value)
  }

  @Test
  fun `a failed first read uses the default until the next successful read`() = runTest {
    val file = spyk(Store(17.seconds))
    var failed = false
    every { file.data } returns
      flow {
        if (!failed) {
          failed = true
          throw IOException()
        }
        emit(17.seconds)
      }
    val store = SeekTimeStore(file)
    assertEquals(20.seconds, store.data.first())
    assertEquals(17.seconds, store.data.first())
    assertEquals(17.seconds, store.value)
  }

  @Test
  fun `cancelling the first read does not publish a default`() = runTest {
    val file = spyk(Store(5.seconds))
    every { file.data } returns flow<Duration> { throw CancellationException() }
    val store = AutoRewindAmountStore(file)
    assertFailsWith<CancellationException> { store.load() }
  }
}
