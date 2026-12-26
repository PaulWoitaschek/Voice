package voice.core.settings

import androidx.datastore.core.DataStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class SettingTest {
  private val store = mockk<DataStore<Int>> { every { data } returns flowOf(20) }

  @Test
  fun `only the value property can change a setting`() {
    val setting = Setting(20)
    assertFalse(setting.flow is MutableStateFlow<*>)
    setting.value = 25
    assertEquals(25, setting.flow.value)
  }

  @Test
  fun `a pending read exposes no default and cannot overwrite an early edit`() = runTest {
    val read = CompletableDeferred<Int>()
    every { store.data } returns flow { emit(read.await()) }
    coEvery { store.updateData(any()) } coAnswers { firstArg<suspend (Int) -> Int>()(20) }
    val setting = store.loadSetting(backgroundScope, 10)
    runCurrent()
    assertNull(setting.flow.value)
    setting.value = 25
    assertEquals(25, setting.value)
    read.complete(20)
    runCurrent()
    assertEquals(25, setting.await())
    coVerify(exactly = 1) {
      val _ = store.updateData(any())
    }
  }

  @Test
  fun `reading a setting does not write it back`() = runTest {
    val setting = store.loadSetting(backgroundScope, 10)
    val _ = setting.await()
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
      val _ = setting.await()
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
    val _ = setting.await()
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
  fun `choosing the fallback before a failed read finishes saves the choice`() = runTest {
    val gate = CompletableDeferred<Unit>()
    var saved = true
    val setting =
      Setting(
        backgroundScope,
        false,
        read = {
          gate.await()
          throw IOException()
        },
        write = { saved = it },
      )
    runCurrent()
    setting.value = false
    gate.complete(Unit)
    runCurrent()
    assertFalse(saved)
  }

  @Test
  fun `choosing the fallback after a failed read saves the choice`() = runTest {
    var saved = true
    val setting =
      Setting(backgroundScope, false, read = { throw IOException() }, write = { saved = it })
    assertFalse(setting.await())
    assertEquals(true, saved)
    setting.value = false
    runCurrent()
    assertFalse(saved)
  }

  @Test
  fun `a failed read uses the default without overwriting the file`() = runTest {
    every { store.data } returns flow { throw IOException() }
    val setting = store.loadSetting(backgroundScope, 10)
    val _ = setting.await()
    runCurrent()
    assertEquals(10, setting.value)
    coVerify(exactly = 0) {
      val _ = store.updateData(any())
    }
  }
}
