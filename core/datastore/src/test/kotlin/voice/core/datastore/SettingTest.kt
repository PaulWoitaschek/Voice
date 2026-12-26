package voice.core.datastore

import androidx.datastore.core.DataStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class SettingTest {
  private val store = mockk<DataStore<Int>> { every { data } returns flowOf(20) }

  @Test
  fun `reading a setting does not write it back`() = runTest {
    val setting = store.loadSetting(backgroundScope, 10)
    runCurrent()
    assertEquals(20, setting.value)
    coVerify(exactly = 0) {
      val _ = store.updateData(any())
    }
  }

  @Test
  fun `quick changes apply immediately and the last value reaches storage after a slow write`() =
    runTest {
      val gate = CompletableDeferred<Unit>()
      var saved = 20
      coEvery { store.updateData(any()) } coAnswers
        {
          val next = firstArg<suspend (Int) -> Int>()(saved)
          if (next == 21) gate.await()
          saved = next
          next
        }
      val setting = store.loadSetting(backgroundScope, 10)
      setting.value++
      runCurrent()
      setting.value++
      setting.value++
      assertEquals(23, setting.value)
      assertEquals(23, setting.flow.value)
      runCurrent()
      assertEquals(20, saved)
      gate.complete(Unit)
      runCurrent()
      assertEquals(23, saved)
    }

  @Test
  fun `a failed write keeps the session value and allows the next change`() = runTest {
    coEvery { store.updateData(any()) } throws IOException() andThen 22
    val setting = store.loadSetting(backgroundScope, 10)
    setting.value = 21
    runCurrent()
    assertEquals(21, setting.value)
    setting.value = 22
    runCurrent()
    coVerify(exactly = 2) {
      val _ = store.updateData(any())
    }
  }

  @Test
  fun `a failed read uses the default without overwriting the file`() = runTest {
    every { store.data } returns flow { throw IOException() }
    val setting = store.loadSetting(backgroundScope, 10)
    runCurrent()
    assertEquals(10, setting.value)
    coVerify(exactly = 0) {
      val _ = store.updateData(any())
    }
  }
}
