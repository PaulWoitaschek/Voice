package voice.core.store.impl

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.store.Store

class StoreInitializerTest {
  @Test
  fun `a slow or damaged file does not delay the other stores at startup`() = runTest {
    var pendingReads = 0
    val slow = mockk<Store<Int>>()
    every { slow.data } returns
      flow {
        pendingReads++
        awaitCancellation()
      }
    val damaged = mockk<Store<Int>>()
    every { damaged.data } returns flow { throw IOException() }
    val invalid = mockk<Store<Boolean>>()
    every { invalid.data } returns flow { throw ClassCastException() }
    var successfulReads = 0
    val healthy = mockk<Store<String?>>()
    every { healthy.data } returns
      flow {
        successfulReads++
        emit(null)
      }

    StoreInitializer(backgroundScope, setOf(slow, damaged, invalid, healthy))
      .onAppStart(mockk<Application>())
    runCurrent()

    assertEquals(1, pendingReads)
    assertEquals(1, successfulReads)
  }
}
