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
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND to PlaybackError.MissingFile,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED to
          PlaybackError.UnsupportedFormat,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED to PlaybackError.UnsupportedFormat,
        PlaybackException.ERROR_CODE_UNSPECIFIED to PlaybackError.Other,
      )
    for ((code, expected) in failures) {
      player.update {
        it.setPlaybackState(Player.STATE_IDLE).setPlayerError(PlaybackException(null, null, code))
      }
      assertEquals(expected, player.livePlaybackStateSnapshot(bookId)?.error)
      assertNull(player.livePlaybackStateSnapshot(BookId("other")))
      player.update { it.setPlayerError(null).setPlaybackState(Player.STATE_BUFFERING) }
      assertNull(player.livePlaybackStateSnapshot(bookId)?.error)
    }
  }

  @Test
  fun `a book that another app's speech holds for a moment still shows as playing`() {
    player.update {
      it.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
    }

    assertEquals(expected = true, actual = player.livePlaybackStateSnapshot(bookId)?.isPlaying)
  }

  @Test
  fun `a tap while another app's speech holds the book for a moment pauses it`() {
    player.update {
      it.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
    }

    assertFalse(player.showsPlayButton())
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
