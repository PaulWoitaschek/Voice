package voice.core.playback

import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import voice.core.data.BookId

@RunWith(AndroidJUnit4::class)
class LivePlaybackStateFlowTest {

  private val scope = TestScope()
  private val bookId = BookId("book")
  private var positionMs = 1_000L
  private val player =
    FakePlayer(bookId).apply {
      update { it.setContentPositionMs { positionMs } }
    }
  private val controller =
    spyk(PlayerControllerImpl(mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk()))

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher(scope.testScheduler))
  }

  @AfterTest
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `selecting a different book without a service does not connect to pause`() = scope.runTest {
    every { controller.connection } returns
      MediaControllerConnection(backgroundScope) { kotlin.test.fail("Unexpected connection") }
    controller.pauseIfCurrentBookDifferentFrom(bookId)
    runCurrent()
    assertFalse(controller.connection.inUse)
  }

  @Test
  fun `reading progress without playback does not connect to the service`() = scope.runTest {
    assertNull(controller.livePlaybackState(bookId))
    assertNull(controller.livePlaybackStateFlow(bookId).stateIn(backgroundScope).value)
    verify(exactly = 0) {
      val _ = controller.connection
    }
  }

  @Test
  fun `reading progress uses the latest position of the matching book without connecting`() =
    scope.runTest {
      controller.livePlayback.attach(player)
      assertEquals(1_000L, controller.livePlaybackState(bookId)?.positionMs)
      positionMs = 1_125L
      assertEquals(1_125L, controller.livePlaybackState()?.positionMs)
      assertNull(controller.livePlaybackState(BookId("other")))
      verify(exactly = 0) {
        val _ = controller.connection
      }
    }

  @Test
  fun `a screen stays open while the service starts stops and starts again`() = scope.runTest {
    controller.livePlaybackStateFlow(bookId).test {
      assertNull(awaitItem())
      controller.livePlayback.attach(player)
      assertEquals(1_000L, awaitItem()?.positionMs)
      positionMs = 1_250L
      advanceTimeBy(249)
      expectNoEvents()
      advanceTimeBy(1)
      runCurrent()
      assertEquals(1_250L, awaitItem()?.positionMs)
      controller.livePlayback.detach(player)
      assertNull(awaitItem())
      assertNull(controller.livePlaybackState())
      advanceTimeBy(1_000)
      expectNoEvents()
      controller.livePlayback.attach(FakePlayer(bookId, 5_000))
      assertEquals(5_000L, awaitItem()?.positionMs)
    }
    verify(exactly = 0) {
      val _ = controller.connection
    }
  }

  @Test
  fun `a screen for another book gets no progress ticks`() = scope.runTest {
    controller.livePlayback.attach(player)
    controller.livePlaybackStateFlow(BookId("other")).test {
      assertNull(awaitItem())
      listenForOneSecond()
      expectNoEvents()
    }
  }

  @Test
  fun `the last screen to close removes the player listener`() = scope.runTest {
    val empty = mockk<Player>(relaxUnitFun = true) { every { currentMediaItem } returns null }
    controller.livePlayback.attach(empty)
    verify(exactly = 0) { empty.addListener(any()) }

    val states = controller.livePlaybackStateFlow()
    states.test {
      assertNull(awaitItem())
      states.test { assertNull(awaitItem()) }
      verify(exactly = 1) { empty.addListener(any()) }
      verify(exactly = 0) { empty.removeListener(any()) }
    }
    verify(exactly = 1) { empty.removeListener(any()) }
  }

  @Test
  fun `a call stops progress ticks until playback resumes`() = scope.runTest {
    controller.livePlayback.attach(player)
    controller.livePlaybackStateFlow().test {
      assertEquals(true, awaitItem()?.isPlaying)
      startCall()
      assertEquals(false, awaitItem()?.isPlaying)
      listenForOneSecond()
      expectNoEvents()
      endCall()
      assertEquals(true, awaitItem()?.isPlaying)
    }
  }

  @Test
  fun `the old service cannot update or detach its replacement`() = scope.runTest {
    val callback = slot<Player.Listener>()
    val old =
      mockk<Player>(relaxUnitFun = true) {
        every { addListener(capture(callback)) } returns Unit
        every { currentMediaItem } returns null
      }
    controller.livePlayback.attach(old)
    controller.livePlaybackStateFlow(bookId).test {
      assertNull(awaitItem())
      controller.livePlayback.attach(player)
      verify { old.removeListener(callback.captured) }
      controller.livePlayback.detach(old)
      assertEquals(1_000L, awaitItem()?.positionMs)
      callback.captured.onEvents(old, mockk { every { containsAny(*anyIntVararg()) } returns true })
      runCurrent()
      expectNoEvents()
      listenForOneSecond()
      assertEquals(2_000L, expectMostRecentItem()?.positionMs)
    }
  }

  @Test
  fun `opening the player during a call shows progress after the call`() = scope.runTest {
    startCall()
    val state = openPlayer()
    assertFalse(player.isPlaying)
    assertEquals(false, state.value?.isPlaying)
    assertEquals(true, state.value?.wantsPlayback)
    assertEquals(true, state.value?.showsPauseButton)
    assertEquals(1_000L, state.value?.positionMs)

    endCall()
    assertTrue(player.isPlaying)
    runCurrent()
    listenForOneSecond()
    assertEquals(2_000L, state.value?.positionMs)
    listenForOneSecond()
    assertEquals(3_000L, state.value?.positionMs)
  }

  @Test
  fun `opening the player during playback shows progress`() = scope.runTest {
    val state = openPlayer()
    assertEquals(1_000L, state.value?.positionMs)

    listenForOneSecond()

    assertEquals(2_000L, state.value?.positionMs)
  }

  @Test
  fun `pausing during a call keeps the player paused after the call`() = scope.runTest {
    startCall()
    val state = openPlayer()
    player.update { it.setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
    endCall()
    runCurrent()

    assertFalse(player.isPlaying)
    assertEquals(false, state.value?.isPlaying)
    assertEquals(false, state.value?.wantsPlayback)
    assertEquals(false, state.value?.showsPauseButton)
    assertEquals(1_000L, state.value?.positionMs)
  }

  private suspend fun TestScope.openPlayer(): StateFlow<LivePlaybackState?> {
    controller.livePlayback.attach(player)
    return controller.livePlaybackStateFlow(bookId).stateIn(backgroundScope)
  }

  private fun startCall() {
    player.update {
      it.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
    }
  }

  private fun endCall() {
    player.update { it.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE) }
  }

  private fun TestScope.listenForOneSecond() {
    positionMs += 1_000L
    advanceTimeBy(1_000L)
    runCurrent()
  }
}
