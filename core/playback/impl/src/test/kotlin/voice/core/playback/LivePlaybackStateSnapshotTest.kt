package voice.core.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import org.junit.runner.RunWith
import voice.core.data.BookId

@RunWith(AndroidJUnit4::class)
class LivePlaybackStateSnapshotTest {

  private val bookId = BookId("book")
  private val player = FakePlayer(bookId)

  @Test
  fun `only the failed book shows an error until playback restarts`() {
    val failures =
      mapOf(
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED to PlaybackError.Network,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT to PlaybackError.Network,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND to PlaybackError.FileAccess,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED to PlaybackError.FileAccess,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION to PlaybackError.FileAccess,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED to
          PlaybackError.UnsupportedFormat,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED to PlaybackError.UnsupportedFormat,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES to
          PlaybackError.UnsupportedFormat,
        PlaybackException.ERROR_CODE_UNSPECIFIED to PlaybackError.Other,
      )
    for ((code, expected) in failures) {
      val error = PlaybackException(null, null, code)
      player.update { it.setPlaybackState(Player.STATE_IDLE).setPlayerError(error) }
      assertEquals(
        PlaybackFailure(expected, error.timestampMs),
        player.livePlaybackStateSnapshot(bookId)?.failure,
      )
      assertNull(player.livePlaybackStateSnapshot(BookId("other")))
      player.update { it.setPlayerError(null).setPlaybackState(Player.STATE_BUFFERING) }
      assertNull(player.livePlaybackStateSnapshot(bookId)?.failure)
    }
  }

  @Test
  fun `an unspecified stream failure does not blame a local file`() {
    val stream = FakePlayer(BookId("abs://book"))
    val error = PlaybackException(null, null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
    stream.update { it.setPlaybackState(Player.STATE_IDLE).setPlayerError(error) }
    assertEquals(PlaybackError.Other, stream.livePlaybackStateSnapshot()?.failure?.error)
  }

  @Test
  fun `a book that another app's speech holds for a moment still shows as playing`() {
    player.update {
      it.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
    }

    val state = requireNotNull(player.livePlaybackStateSnapshot(bookId))
    assertFalse(state.isPlaying)
    assertEquals(true, state.wantsPlayback)
    assertEquals(true, state.showsPauseButton)
  }

  @Test
  fun `a tap while another app's speech holds the book for a moment pauses it`() {
    player.update {
      it.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
    }

    assertFalse(player.showsPlayButton())
  }

  @Test
  fun `buffering protects progress while the clock stands still`() {
    player.update { it.setPlaybackState(Player.STATE_BUFFERING) }
    val state = requireNotNull(player.livePlaybackStateSnapshot(bookId))
    assertFalse(state.isPlaying)
    assertEquals(true, state.wantsPlayback)
    assertEquals(true, state.showsPauseButton)
  }

  @Test
  fun `a retained play request at the end or after an error allows a new start`() {
    for (state in listOf(Player.STATE_ENDED, Player.STATE_IDLE)) {
      player.update {
        val error =
          if (state == Player.STATE_IDLE)
            PlaybackException(null, null, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
          else null
        it.setPlaybackState(state).setPlayerError(error)
      }
      val snapshot = requireNotNull(player.livePlaybackStateSnapshot(bookId))
      assertFalse(snapshot.isPlaying)
      assertFalse(snapshot.wantsPlayback)
      assertFalse(snapshot.showsPauseButton)
    }
  }

  @Test
  fun `a playing book shows as playing`() {
    assertEquals(expected = true, actual = player.livePlaybackStateSnapshot(bookId)?.isPlaying)
  }

  @Test
  fun `a paused book shows as paused`() {
    player.update { it.setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }

    assertEquals(expected = false, actual = player.livePlaybackStateSnapshot(bookId)?.isPlaying)
  }
}
