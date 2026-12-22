package voice.core.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.data.BookId

class PlaybackOrderTest {
  private val scope = TestScope()
  private val order = PlaybackOrder(scope.backgroundScope)
  private val seeks = PendingSeeks(scope.backgroundScope)
  private val book = BookId("a")
  private val other = BookId("b")

  @Test
  fun `a manual jump replaces a rewind even before it starts`() = scope.runTest {
    seeks.autoRewind({ 5 }) { error("late rewind") }
    seeks.jump()
    runCurrent()
    assertEquals(0, seeks.count)
  }

  @Test
  fun `a pause cancels a restart waiting for the book`() = scope.runTest {
    val ready = CompletableDeferred<Int>()
    var position = 15
    seeks.restart({ ready.await() }) { position = it }
    seeks.playOrPause()
    ready.complete(0)
    runCurrent()
    assertEquals(15, position)
    assertEquals(0, seeks.count)
  }

  @Test
  fun `two skips after a pause both count`() = scope.runTest {
    val step = CompletableDeferred<Int>()
    var position = 15
    seeks.autoRewind({ 5 }) { position -= it }
    repeat(2) { seeks.launchSkip({ step.await() }) { position += it } }
    step.complete(10)
    runCurrent()
    assertEquals(35, position)
    assertEquals(0, seeks.count)
  }

  @Test
  fun `replacing the playlist drops old skips without losing a new one`() = scope.runTest {
    val old = CompletableDeferred<Int>()
    val next = CompletableDeferred<Int>()
    var position = 0
    seeks.launchSkip({ old.await() }) { position += it }
    seeks.clear()
    seeks.launchSkip({ next.await() }) { position += it }
    old.complete(20)
    runCurrent()
    assertEquals(1, seeks.count)
    next.complete(10)
    runCurrent()
    assertEquals(10, position)
    assertEquals(0, seeks.count)
  }

  @Test
  fun `a successful mark replaces old readings for its book and keeps settings`() = scope.runTest {
    var position = 0
    var speed = 1
    var otherPosition = 0
    order.mark(
      book,
      save = {
        val _ = order.save(book, CommandEffect.Position) { position = 20 }
        val _ = order.save(book, CommandEffect.Settings) { speed = 2 }
        val _ = order.save(other, CommandEffect.Position) { otherPosition = 30 }
        position = 60
        true
      },
      read = { null },
      apply = { error("book not loaded") },
    )
    runCurrent()
    assertEquals(60, position)
    assertEquals(2, speed)
    assertEquals(30, otherPosition)
  }

  @Test
  fun `a failed mark keeps the position reported during the save`() = scope.runTest {
    var position = 0
    order.mark(
      book,
      save = {
        val _ = order.save(book, CommandEffect.Position) { position = 20 }
        false
      },
      read = { error("failed mark") },
      apply = { error("failed mark") },
    )
    order.awaitPositionSave(book)
    assertEquals(20, position)
  }

  @Test
  fun `a speed command and its write allow an incoming position`() = scope.runTest {
    val gate = CompletableDeferred<Unit>()
    order.command(book, CommandEffect.Settings, switch = true, selection = { book }) {
      val _ = order.save(book, CommandEffect.Settings) { gate.await() }
      assertFalse(order.hasPositionChange(book))
    }
    assertFalse(order.hasPositionChange(book))
    gate.complete(Unit)
    order.awaitPositionSave(book)
  }

  @Test
  fun `overlapping commands protect the position until the last command completes or is cancelled`() =
    scope.runTest {
      val pending = launch {
        order.loadedCommand(book, CommandEffect.Position) { awaitCancellation() }
      }
      runCurrent()
      order.loadedCommand(book, CommandEffect.Position) {}
      assertTrue(order.hasPositionChange(book))
      pending.cancelAndJoin()
      assertFalse(order.hasPositionChange(book))
    }

  @Test
  fun `two commands for one book run in order`() = scope.runTest {
    val ready = CompletableDeferred<Unit>()
    var position = 0
    launch {
      order.command(book, CommandEffect.Position, switch = false, selection = { book }) {
        ready.await()
        position = 15
      }
    }
    launch {
      order.command(book, CommandEffect.Position, switch = true, selection = { book }) {
        position += 10
      }
    }
    runCurrent()
    assertEquals(0, position)
    ready.complete(Unit)
    runCurrent()
    assertEquals(25, position)
  }

  @Test
  fun `a switch cancels an earlier command but a selected book command cannot switch back`() =
    scope.runTest {
      val first = launch {
        order.command(book, CommandEffect.Position, switch = true, selection = { book }) {
          awaitCancellation()
        }
      }
      runCurrent()
      order.command(other, CommandEffect.Position, switch = true, selection = { book }) {
        runCurrent()
        assertTrue(first.isCancelled)
        order.command(book, CommandEffect.Position, switch = false, selection = { book }) {
          error("stale command")
        }
      }
      assertFalse(order.hasPositionChange(other))
    }
}
