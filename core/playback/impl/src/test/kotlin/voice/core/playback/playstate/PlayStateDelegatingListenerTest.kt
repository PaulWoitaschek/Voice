package voice.core.playback.playstate

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.store.CurrentBookStore
import voice.core.playback.FakePlayer
import voice.core.playback.MemoryStore
import voice.core.playback.playstate.PlayStateManager.PlayState
import voice.core.playback.session.MediaId
import voice.core.playback.session.encode

@RunWith(AndroidJUnit4::class)
class PlayStateDelegatingListenerTest {

  private val scope = TestScope()
  private val source = PlayStateSource()
  private val playStateManager = PlayStateModule.playStateManager(source)
  private val currentBookStore = MemoryStore<BookId?>(BookId("opened"))
  private val dune = BookId("dune")
  private val player = FakePlayer(dune)
  private val hidden = mutableSetOf<BookId>()

  init {
    PlayStateDelegatingListener(
        source,
        CurrentBookStore(currentBookStore.data, currentBookStore::updateData) { it !in hidden },
        scope,
      )
      .attachTo(player)
  }

  @Test
  fun `readers cannot change playback state through the flow`() {
    assertFalse(playStateManager.playStateFlow is MutableStateFlow<*>)
  }

  @Test
  fun `a playing player names its book`() {
    assertEquals(expected = PlayState.Playing(dune), actual = playStateManager.playState)
  }

  @Test
  fun `the book that plays becomes the current book`() = scope.runTest {
    runCurrent()

    assertEquals(expected = dune, actual = currentBookStore.data.first())
  }

  @Test
  fun `resuming from the headset selects the loaded book after opening another one`() =
    scope.runTest {
      runCurrent()
      player.update {
        it.setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
      }
      currentBookStore.updateData { BookId("other") }

      player.update { it.setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
      runCurrent()

      assertEquals(dune, currentBookStore.data.first())
    }

  @Test
  fun `a headset cannot reselect a book hidden while paused`() = scope.runTest {
    runCurrent()
    player.update { it.setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
    hidden.add(dune)
    val other = BookId("other")
    currentBookStore.updateData { other }

    player.update { it.setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
    runCurrent()

    assertEquals(other, currentBookStore.data.first())
    assertEquals(PlayState.Playing(dune), playStateManager.playState)
  }

  @Test
  fun `a pause is paused`() {
    player.update { it.setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }

    assertEquals(expected = PlayState.Paused, actual = playStateManager.playState)
  }

  @Test
  fun `a call keeps the play request until the listener pauses`() {
    player.update {
      it.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
    }
    assertEquals(PlayState.Playing(dune), playStateManager.playState)
    player.update { it.setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
    player.update { it.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE) }
    assertEquals(PlayState.Paused, playStateManager.playState)
  }

  @Test
  fun `another book in the player plays`() {
    val hyperion = BookId("hyperion")
    val mediaItem =
      MediaItem.Builder()
        .setMediaId(MediaId.Chapter(hyperion, ChapterId("chapter")).encode())
        .build()

    player.update {
      it.setPlaylist(listOf(MediaItemData.Builder("hyperion").setMediaItem(mediaItem).build()))
    }

    assertEquals(expected = PlayState.Playing(hyperion), actual = playStateManager.playState)
  }
}
