package voice.core.playback

import androidx.media3.session.MediaController
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class MediaControllerConnectionTest {

  private val scope = TestScope()

  @Test
  fun `reading the connection does not start it`() = scope.runTest {
    val connection = MediaControllerConnection(backgroundScope) { fail() }
    assertNull(connection.connected)
    assertFalse(connection.inUse)
  }

  @Test
  fun `only commands extend the five second idle period`() = scope.runTest {
    val first = controller()
    val second = controller()
    val connection = connection(CompletableDeferred(first), CompletableDeferred(second))

    connection.withController { it.play() }
    advanceTimeBy(4.seconds)
    connection.withController { it.pause() }
    advanceTimeBy(4.seconds)
    assertSame(first, connection.connected)
    verify(exactly = 0) { first.release() }
    advanceTimeBy(1.seconds)
    runCurrent()
    verify(exactly = 1) { first.release() }
    assertNull(connection.connected)

    connection.withController { it.play() }
    verify { second.play() }
  }

  @Test
  fun `commands share a pending connection and keep it until the last command ends`() =
    scope.runTest {
      val pending = CompletableDeferred<MediaController>()
      val connection = connection(pending)
      val slow = launch { connection.withController { awaitCancellation() } }
      launch { connection.withController { it.play() } }
      runCurrent()
      assertTrue(connection.inUse)
      assertNull(connection.connected)

      val controller = controller()
      pending.complete(controller)
      advanceTimeBy(6.seconds)
      verify { controller.play() }
      assertTrue(connection.inUse)
      verify(exactly = 0) { controller.release() }

      slow.cancelAndJoin()
      assertFalse(connection.inUse)
      advanceTimeBy(5.seconds)
      runCurrent()
      verify(exactly = 1) { controller.release() }
    }

  @Test
  fun `cancelling one waiter leaves the connection for the other command`() = scope.runTest {
    val pending = CompletableDeferred<MediaController>()
    val connection = connection(pending)
    val first = launch { connection.withController { fail() } }
    launch { connection.withController { it.play() } }
    runCurrent()
    first.cancelAndJoin()
    advanceTimeBy(6.seconds)
    assertTrue(connection.inUse)
    val controller = controller()
    pending.complete(controller)
    runCurrent()
    verify { controller.play() }
  }

  @Test
  fun `an abandoned connection is cancelled after five seconds`() = scope.runTest {
    val pending = CompletableDeferred<MediaController>()
    val connection = connection(pending)
    val command = launch { connection.withController { fail() } }
    runCurrent()
    command.cancelAndJoin()
    assertFalse(connection.inUse)
    assertTrue(pending.isActive)
    advanceTimeBy(5.seconds)
    runCurrent()
    assertTrue(pending.isCancelled)
  }

  @Test
  fun `a controller that arrives after cancellation is released`() = scope.runTest {
    val pending = CompletableDeferred<MediaController>()
    val connection = connection(pending)
    val command = launch { connection.withController { fail() } }
    runCurrent()
    command.cancelAndJoin()
    val controller = controller()
    pending.complete(controller)
    advanceTimeBy(5.seconds)
    runCurrent()
    verify(exactly = 1) { controller.release() }
  }

  @Test
  fun `command failures propagate and still release the controller`() = scope.runTest {
    val controller = controller()
    val connection = connection(CompletableDeferred(controller))
    assertFailsWith<IllegalStateException> { connection.withController { error("Command failed") } }
    assertFalse(connection.inUse)
    advanceTimeBy(5.seconds)
    runCurrent()
    verify(exactly = 1) { controller.release() }
  }

  @Test
  fun `a failed or cancelled connection is retried on the next command`() = scope.runTest {
    val failed =
      CompletableDeferred<MediaController>().apply { completeExceptionally(SecurityException()) }
    val cancelled = CompletableDeferred<MediaController>().apply { cancel() }
    val controller = controller()
    val connection = connection(failed, cancelled, CompletableDeferred(controller))

    connection.withController { fail() }
    assertFalse(connection.inUse)
    assertNull(connection.connected)
    connection.withController { fail() }
    assertFalse(connection.inUse)
    assertNull(connection.connected)
    connection.withController { it.play() }
    verify { controller.play() }
  }

  @Test
  fun `a dropped connection is released and retried`() = scope.runTest {
    val dropped = controller()
    val next = controller()
    val connection = connection(CompletableDeferred(dropped), CompletableDeferred(next))
    connection.withController { it.play() }
    every { dropped.isConnected } returns false
    assertNull(connection.connected)

    connection.withController { it.pause() }
    verify(exactly = 1) { dropped.release() }
    verify { next.pause() }
  }

  private fun connection(vararg controllers: Deferred<MediaController>): MediaControllerConnection {
    val remaining = controllers.iterator()
    return MediaControllerConnection(scope.backgroundScope) { remaining.next() }
  }

  private fun controller(): MediaController =
    mockk(relaxUnitFun = true) {
      every { isConnected } returns true
    }
}
