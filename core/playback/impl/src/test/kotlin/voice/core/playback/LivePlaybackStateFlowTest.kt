package voice.core.playback

import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import voice.core.data.BookId

@RunWith(AndroidJUnit4::class)
class LivePlaybackStateFlowTest {

  private val scope = TestScope()
  private val bookId = BookId("book")
  private val player = FakePlayer(bookId)
  private var positionMs = 1_000L
  private val mediaController =
    mockk<MediaController> {
      every { addListener(any()) } answers { player.addListener(firstArg()) }
      every { removeListener(any()) } answers { player.removeListener(firstArg()) }
      every { currentMediaItem } answers { player.currentMediaItem }
      every { currentPosition } answers { positionMs }
      every { nextMediaItemIndex } answers { player.nextMediaItemIndex }
      every { duration } answers { player.duration }
      every { playbackState } answers { player.playbackState }
      every { isPlaying } answers { player.isPlaying }
      every { playWhenReady } answers { player.playWhenReady }
      every { playbackSuppressionReason } answers { player.playbackSuppressionReason }
      every { playbackParameters } answers { player.playbackParameters }
      every { playerError } answers { player.playerError }
    }
  private val controller =
    mockk<PlayerControllerImpl> {
      coEvery { awaitConnect() } returns mediaController
      every { livePlaybackStateFlow(any()) } answers { callOriginal() }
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

  private suspend fun TestScope.openPlayer() =
    controller.livePlaybackStateFlow(bookId).stateIn(backgroundScope)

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
