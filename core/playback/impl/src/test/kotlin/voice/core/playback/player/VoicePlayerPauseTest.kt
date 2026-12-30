package voice.core.playback.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import voice.core.data.BookId
import voice.core.data.ListeningEvent

internal class VoicePlayerPauseTest : VoicePlayerFixture(Dispatchers.Main.immediate) {

  @Test
  fun `the timer stop comes before an immediate play from a headset and timer restart`() =
    scope.runTest {
      setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
      player.prepare()
      awaitReady()

      withAppController { app ->
        player.play()
        app.pauseForSleepTimer(10.seconds)
        playFromOutside(ListeningEvent.Source.Headset)
        app.record(ListeningEvent.Type.SleepTimerStarted, ListeningEvent.Source.SleepTimer)
        runControllerCommands()
      }

      assertTrue(player.playWhenReady)
      assertEquals(
        listOf(
          ListeningEvent.Type.SleepTimerEnded,
          ListeningEvent.Type.Play,
          ListeningEvent.Type.SleepTimerStarted,
        ),
        historyEvents.map { it.type },
      )
      assertEquals(3_000L, historyEvents.first().time)
    }

  @Test
  fun `with automatic rewind off the timer records where the fade rewind stops`() = scope.runTest {
    autoRewindAmountStore.updateData { 0.seconds }
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    player.play()

    player.pauseForSleepTimer(10.seconds)
    runControllerCommands()

    player.shouldHavePosition(0, 5_000)
    assertEquals(player.currentPosition, historyEvents.single().time)
  }

  @Test
  fun `a jump that cancels automatic rewind keeps the timer entry at the pause`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    player.play()

    player.pauseForSleepTimer(10.seconds)
    assertTrue(player.hasPendingSeek)
    player.seekTo(1, 15_000)
    runControllerCommands()

    player.shouldHavePosition(1, 15_000)
    val event = historyEvents.single()
    assertEquals(currentBook.chapters.first().id, event.chapterId)
    assertEquals(5_000L, event.time)
  }

  @Test
  fun `a second pause replaces a scheduled rewind`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    autoRewindAmountStore.updateData { 5.seconds }
    repeat(2) {
      player.play()
      player.pause()
    }
    autoRewindAmountStore.updateData { 10.seconds }
    runControllerCommands()
    player.shouldHavePosition(0, 10_000)
    assertFalse(player.hasPendingSeek)
  }

  @Test
  fun `two skips right after pause replace only the automatic rewind`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    seekTimeStore.updateData { 10.seconds }
    player.play()
    player.pause()
    player.seekForward()
    player.seekForward()
    runControllerCommands()
    player.shouldHavePosition(0, 35_000)
    assertFalse(player.hasPendingSeek)
  }

  @Test
  fun `a scheduled rewind stays with the original book`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    player.play()
    player.pause()
    assertTrue(player.hasPendingSeek)
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 30_000, bookId = BookId("second"))
    player.prepare()
    awaitReady()
    assertFalse(player.hasPendingSeek)
    player.shouldHavePosition(0, 30_000)
  }

  @Test
  fun `a jump immediately after pause cancels the rewind`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    player.play()
    player.pause()
    assertTrue(player.hasPendingSeek)
    player.seekTo(1, 15_000)
    assertFalse(player.hasPendingSeek)
    awaitSkip()
    player.shouldHavePosition(1, 15_000)
    assertFalse(player.playWhenReady)
  }
}
