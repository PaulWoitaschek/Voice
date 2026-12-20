package voice.core.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import voice.core.data.ListeningEvent.Type

class PlaybackFactsTest {
  private val playing =
    PlaybackFacts(
      idle = false,
      ended = false,
      failed = false,
      playWhenReady = true,
      atBookEnd = false,
    )

  @Test
  fun `a skip or bookmark keeps the play request while playing or paused`() {
    for (facts in listOf(playing, playing.copy(playWhenReady = false))) {
      for (command in listOf(Type.SkipBack, Type.SkipForward, Type.BookmarkJump)) {
        assertEquals(PlaybackAction.Keep, facts.actionFor(command))
      }
    }
  }

  @Test
  fun `at the end a bookmark or skip stays paused and play restarts the book`() {
    val finished = playing.copy(ended = true, atBookEnd = true)
    assertEquals(PlaybackAction.Pause, finished.actionFor(Type.SkipBack))
    assertEquals(PlaybackAction.Pause, finished.actionFor(Type.BookmarkJump))
    for (command in listOf(null, Type.Seek, Type.ChapterChange, Type.JumpBack)) {
      assertEquals(PlaybackAction.Pause, finished.actionForLoad(command, sameBook = true))
    }
    assertEquals(PlaybackAction.Restart, finished.actionFor(Type.Play))
  }

  @Test
  fun `only play carries a play request to a different book`() {
    val finished = playing.copy(ended = true, atBookEnd = true)
    for (command in listOf(null, Type.Seek, Type.SkipBack)) {
      assertEquals(PlaybackAction.Pause, finished.actionForLoad(command, sameBook = false))
    }
    assertEquals(PlaybackAction.Play, finished.actionForLoad(Type.Play, sameBook = false))
  }

  @Test
  fun `play retries after an error and either skip stays paused`() {
    val failed = playing.copy(idle = true, failed = true)
    assertEquals(PlaybackAction.Play, failed.actionFor(Type.Play))
    assertEquals(PlaybackAction.Pause, failed.actionFor(Type.SkipBack))
    assertEquals(PlaybackAction.Pause, failed.actionFor(Type.SkipForward))
  }
}
