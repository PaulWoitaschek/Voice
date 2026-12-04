package voice.core.playback

import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.runner.RunWith
import voice.core.data.BookId

@RunWith(AndroidJUnit4::class)
class LivePlaybackStateSnapshotTest {

  private val bookId = BookId("book")
  private val player = FakePlayer(bookId)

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
