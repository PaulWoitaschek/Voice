package voice.core.playback

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.store.Store

class PlaybackIntervalInitializerTest {
  @Test
  fun `startup reads both intervals in parallel and shares the first read with another reader`() =
    runTest {
      val skipFile = spyk(Store(17.seconds))
      val rewindFile = spyk(Store(5.seconds))
      val skip = CompletableDeferred<Duration>()
      val rewind = CompletableDeferred<Duration>()
      var skipReads = 0
      var rewindReads = 0
      every { skipFile.data } returns
        flow {
          skipReads++
          emit(skip.await())
        }
      every { rewindFile.data } returns
        flow {
          rewindReads++
          emit(rewind.await())
        }
      val seekTime = SeekTimeStore(skipFile)
      val autoRewind = AutoRewindAmountStore(rewindFile)
      PlaybackIntervalInitializer(backgroundScope, seekTime, autoRewind)
        .onAppStart(mockk<Application>())
      runCurrent()
      assertEquals(1, skipReads)
      assertEquals(1, rewindReads)

      val reader = async { seekTime.data.first() }
      rewind.complete(5.seconds)
      runCurrent()
      assertFalse(reader.isCompleted)
      assertEquals(5.seconds, autoRewind.value)
      skip.complete(17.seconds)
      assertEquals(17.seconds, reader.await())

      seekTime.load()
      autoRewind.load()
      assertEquals(1, skipReads)
      assertEquals(1, rewindReads)
    }
}
