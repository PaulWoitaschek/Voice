package voice.core.playback.player

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.robolectric.Shadows.shadowOf
import voice.core.data.BookId
import voice.core.data.ChapterMark
import voice.core.data.ListeningEvent
import voice.core.playback.history.AutomaticPauseRecorder
import voice.core.playback.history.CommandSource
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.nextChapterTarget
import voice.core.playback.previousChapterIndex
import voice.core.playback.session.search.book
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerState

internal class VoicePlayerNavigationTest : VoicePlayerFixture() {

  @Test
  fun `0_30 in a chapter, skip forward moves by the skip amount`() = scope.runTest {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, currentChapter = chapters[0], positionInChapter = 30_000)
    seekTimeStore.updateData { 20.seconds }
    player.prepare()
    awaitReady()

    player.seekForward()
    player.shouldHavePosition(0, 50_000)
  }

  @Test
  fun `skipping forward exactly to a chapter end keeps the sleep timer on for the next chapter`() =
    checkChapterTimerAfterSkippingBackAndForward(offsetMs = 0)

  @Test
  fun `skipping forward 1 ms past a chapter end keeps the sleep timer on for the next chapter`() =
    checkChapterTimerAfterSkippingBackAndForward(offsetMs = 1)

  private fun checkChapterTimerAfterSkippingBackAndForward(offsetMs: Long) = scope.runTest {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, currentChapter = chapters.last(), positionInChapter = offsetMs)
    seekTimeStore.updateData { 20.seconds }
    player.prepare()
    awaitReady()
    player.seekBack()
    awaitSkip()
    assertEquals(20_000L - offsetMs, player.duration - player.currentPosition)
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    player.seekForward()
    awaitSkip()
    player.shouldHavePosition(1, 0)
    assertFalse(player.playWhenReady)
    assertEquals(SleepTimerState.Enabled.WithEndOfChapter, sleepTimer.state.value)

    player.play()
    TestPlayerRunHelper.advance(internalPlayer).untilPosition(1, 3_000)
    assertTrue(player.isPlaying)
    assertEquals(SleepTimerState.Enabled.WithEndOfChapter, sleepTimer.state.value)
  }

  @Test
  fun `10 seconds before the end of a chapter, skip forward goes to the start of the next chapter`() =
    scope.runTest {
      val chapters = twoChaptersOfAMinute()
      setMediaItems(chapters, currentChapter = chapters[0], positionInChapter = 50_000)
      seekTimeStore.updateData { 20.seconds }
      player.prepare()
      awaitReady()

      player.seekForward()
      player.shouldHavePosition(1, 0)
    }

  @Test
  fun `10 seconds before the end of a chapter, skip forward on headphones goes to the start of the next chapter`() =
    scope.runTest {
      val chapters = twoChaptersOfAMinute()
      setMediaItems(chapters, currentChapter = chapters[0], positionInChapter = 50_000)
      seekTimeStore.updateData { 20.seconds }
      player.prepare()
      awaitReady()
      every { commandSourceResolver.current() } returns
        CommandSource(ListeningEvent.Source.Bluetooth)

      player.seekToNext()
      player.shouldHavePosition(1, 0)
    }

  @Test
  fun `skip forward into a chapter mark goes to its start, and the next skip moves by the skip amount`() =
    scope.runTest {
      setMediaItems(
        listOf(
          chapter(
            ChapterMark(startMs = 0, endMs = 19_999, name = null),
            ChapterMark(startMs = 20_000, endMs = 60_000, name = null),
          ),
        ),
      )
      seekTimeStore.updateData { 7.seconds }
      player.seekTo(0, 14_000)
      player.prepare()
      awaitReady()

      player.seekForward()
      player.shouldHavePosition(1, 0)

      player.seekForward()
      player.shouldHavePosition(1, 7_000)
    }

  @Test
  fun `after the book ends, rewind from any control goes back 20 seconds and stays paused`() =
    scope.runTest {
      setMediaItems(twoChaptersOfAMinute())
      seekTimeStore.updateData { 20.seconds }
      player.prepare()
      awaitReady()

      listOf(
          ListeningEvent.Source.Headset to player::seekToPrevious,
          ListeningEvent.Source.Car to player::seekToPreviousMediaItem,
          ListeningEvent.Source.Watch to player::seekToPrevious,
          ListeningEvent.Source.Notification to player::seekBack,
        )
        .forEach { (source, rewind) ->
          player.seekTo(1, 58_000)
          TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)
          shadowOf(Looper.getMainLooper()).idle()
          assertFalse(player.isPlaying)
          every { commandSourceResolver.current() } returns CommandSource(source)

          rewind()

          player.shouldHavePosition(1, player.duration - 20_000)
          awaitReady()
          shadowOf(Looper.getMainLooper()).idle()
          assertFalse(player.isPlaying)
        }
    }

  @Test
  fun `while playing at 0_50, rewind on headphones keeps playing from 0_30`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute())
    seekTimeStore.updateData { 20.seconds }
    player.seekTo(1, 50_000)
    player.prepare()
    awaitReady()
    player.play()
    every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)

    player.seekToPrevious()

    player.shouldHavePosition(1, 30_000)
    TestPlayerRunHelper.advance(internalPlayer).untilPosition(1, 31_000)
    assertTrue(player.isPlaying)
  }

  @Test
  fun `seekToPrevious carries over into the previous chapter mark`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 4_999, name = null),
          ChapterMark(startMs = 5_000, endMs = 12_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 4_999, name = null),
          ChapterMark(startMs = 5_000, endMs = 12_001, name = null),
        ),
      ),
    )

    seekTimeStore.updateData { 5.seconds }

    player.seekTo(1, 12_000)
    player.prepare()
    awaitReady()

    player.shouldHavePosition(1, 6_999)

    player.seekToPrevious()
    player.shouldHavePosition(1, 1_999)

    player.seekToPrevious()
    player.shouldHavePosition(0, 1_998)

    player.seekToPrevious()
    player.shouldHavePosition(0, 0)

    player.seekToPrevious()
    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `next goes to the start of the next chapter`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.prepare()
    awaitReady()
    player.shouldHavePosition(0, 0)

    player.next()
    player.shouldHavePosition(1, 0)

    player.next()
    player.shouldHavePosition(2, 0)

    player.next()
    player.shouldHavePosition(3, 0)
  }

  @Test
  fun `last chapter, playing, next goes to the end, completed, playback stops`() = scope.runTest {
    setMediaItems(listOf(twelveChapters()))
    player.seekTo(11, 5_000)
    player.prepare()
    awaitReady()
    player.play()

    player.next()
    TestPlayerRunHelper.advance(internalPlayer).untilPendingCommandsAreFullyHandled()
    player.shouldHavePosition(11, 19_999)

    TestPlayerRunHelper.advance(internalPlayer).untilState(Player.STATE_ENDED)
    shadowOf(Looper.getMainLooper()).idle()
    player.shouldHavePosition(11, 19_999)
    assertFalse(player.isPlaying)
  }

  @Test
  fun `last chapter, already at its end, next does nothing`() = scope.runTest {
    setMediaItems(listOf(twelveChapters()))
    player.seekTo(11, 19_999)
    player.prepare()
    awaitReady()

    assertNull(player.nextChapterTarget())
  }

  @Test
  fun `last chapter, next on headphones or in the car skips by the skip amount`() = scope.runTest {
    setMediaItems(listOf(twelveChapters()))
    seekTimeStore.updateData { 7.seconds }
    player.seekTo(11, 5_000)
    player.prepare()
    awaitReady()

    player.seekToNext()
    player.shouldHavePosition(11, 12_000)

    player.seekToNextMediaItem()
    player.shouldHavePosition(11, 19_000)
  }

  @Test
  fun `last chapter, paused, next goes to the end, completed, stays paused`() = scope.runTest {
    setMediaItems(listOf(twelveChapters()))
    player.seekTo(11, 5_000)
    player.prepare()
    awaitReady()

    player.next()
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(internalPlayer)
    shadowOf(Looper.getMainLooper()).idle()

    player.shouldHavePosition(11, 19_999)
    assertFalse(player.playWhenReady)
  }

  @Test
  fun `last chapter, paused, next turns off the end of chapter sleep timer`() = scope.runTest {
    setMediaItems(listOf(twelveChapters()))
    player.seekTo(11, 5_000)
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    player.next()
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(internalPlayer)
    shadowOf(Looper.getMainLooper()).idle()

    player.shouldHavePosition(11, 19_999)
    assertFalse(player.playWhenReady)
    assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
    assertTrue(historyEvents.isEmpty())

    player.play()
    player.shouldHavePosition(0, 0)
    assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
  }

  @Test
  fun `last chapter, end of chapter sleep timer on, next goes to the end, playback stops, the timer turns off`() =
    scope.runTest {
      setMediaItems(listOf(twelveChapters()))
      player.seekTo(11, 5_000)
      player.prepare()
      awaitReady()
      sleepTimer.enable(SleepTimerMode.EndOfChapter)
      player.play()

      player.next()
      TestPlayerRunHelper.advance(internalPlayer).untilPendingCommandsAreFullyHandled()
      player.shouldHavePosition(11, 19_999)

      TestPlayerRunHelper.advance(internalPlayer).untilPlayWhenReadyIs(false)
      shadowOf(Looper.getMainLooper()).idle()

      player.shouldHavePosition(11, 19_999)
      assertFalse(player.isPlaying)
      assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
    }

  @Test
  fun `last chapter, 30 seconds before the end, skip forward goes to 10 seconds before the end`() =
    scope.runTest {
      setMediaItems(twoChaptersOfAMinute())
      seekTimeStore.updateData { 20.seconds }
      player.seekTo(1, 29_999)
      player.prepare()
      awaitReady()

      player.seekForward()

      player.shouldHavePosition(1, 49_999)
    }

  @Test
  fun `last chapter, 10 seconds before the end, playing, skip forward goes to the end, completed, playback stops`() =
    scope.runTest {
      AutomaticPauseRecorder(historyRecorder).attachTo(player)
      setMediaItems(twoChaptersOfAMinute())
      seekTimeStore.updateData { 20.seconds }
      player.seekTo(1, 49_999)
      player.prepare()
      awaitReady()
      player.play()

      player.seekForward()
      player.shouldHavePosition(1, 59_999)

      TestPlayerRunHelper.advance(internalPlayer).untilState(Player.STATE_ENDED)
      shadowOf(Looper.getMainLooper()).idle()
      advanceUntilIdle()
      player.shouldHavePosition(1, 59_999)
      assertFalse(player.isPlaying)
      assertEquals(
        expected = listOf(ListeningEvent.Type.Pause to 59_999L),
        actual = historyEvents.map { it.type to it.time },
      )
    }

  @Test
  fun `last chapter, 10 seconds before the end, paused, skip forward goes to the end, completed, stays paused`() =
    checkPausedSkipToBookEnd(remainingMs = 10_000)

  @Test
  fun `skipping forward exactly to the book end stays paused and turns off the sleep timer`() =
    checkPausedSkipToBookEnd(remainingMs = 20_000)

  private fun checkPausedSkipToBookEnd(remainingMs: Long) = scope.runTest {
    setMediaItems(twoChaptersOfAMinute())
    seekTimeStore.updateData { 20.seconds }
    player.seekTo(1, 59_999 - remainingMs)
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    player.seekForward()
    player.shouldHavePosition(1, 59_999)

    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(internalPlayer)
    shadowOf(Looper.getMainLooper()).idle()
    player.shouldHavePosition(1, 59_999)
    assertFalse(player.playWhenReady)
    assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
  }

  @Test
  fun `last chapter, 10 seconds before the end, end of chapter sleep timer on, skip forward goes to the end, completed, playback stops, the timer turns off`() =
    scope.runTest {
      setMediaItems(twoChaptersOfAMinute())
      seekTimeStore.updateData { 20.seconds }
      player.seekTo(1, 49_999)
      player.prepare()
      awaitReady()
      sleepTimer.enable(SleepTimerMode.EndOfChapter)
      player.play()

      player.seekForward()
      player.shouldHavePosition(1, 59_999)

      TestPlayerRunHelper.advance(internalPlayer).untilPlayWhenReadyIs(false)
      shadowOf(Looper.getMainLooper()).idle()
      player.shouldHavePosition(1, 59_999)
      assertFalse(player.isPlaying)
      assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
    }

  @Test
  fun `last chapter, at the end of the book, skip forward does nothing`() = scope.runTest {
    AutomaticPauseRecorder(historyRecorder).attachTo(player)
    setMediaItems(twoChaptersOfAMinute())
    seekTimeStore.updateData { 20.seconds }
    player.seekTo(1, 49_999)
    player.prepare()
    awaitReady()
    player.play()
    player.seekForward()
    TestPlayerRunHelper.advance(internalPlayer).untilState(Player.STATE_ENDED)
    shadowOf(Looper.getMainLooper()).idle()
    advanceUntilIdle()
    val eventsAtTheEnd = historyEvents.toList()

    player.seekToNext()
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(internalPlayer)
    shadowOf(Looper.getMainLooper()).idle()
    advanceUntilIdle()

    player.shouldHavePosition(1, 59_999)
    assertEquals(expected = Player.STATE_ENDED, actual = player.playbackState)
    assertEquals(expected = eventsAtTheEnd, actual = historyEvents)
  }

  @Test
  fun `last chapter, 10 seconds before the end, next on headphones goes to the end, completed, playback stops, no jump back`() =
    scope.runTest {
      val chapters = twoChaptersOfAMinute()
      setMediaItems(chapters, currentChapter = chapters[1], positionInChapter = 49_999)
      seekTimeStore.updateData { 20.seconds }
      player.prepare()
      awaitReady()
      every { commandSourceResolver.current() } returns
        CommandSource(ListeningEvent.Source.Bluetooth)
      player.play()

      player.seekToNext()
      player.shouldHavePosition(1, 59_999)

      TestPlayerRunHelper.advance(internalPlayer).untilState(Player.STATE_ENDED)
      shadowOf(Looper.getMainLooper()).idle()
      player.shouldHavePosition(1, 59_999)
      assertFalse(player.isPlaying)
      assertEquals(
        expected = listOf(ListeningEvent.Type.Play, ListeningEvent.Type.SkipForward),
        actual = historyEvents.map { it.type },
      )
      assertNull(historyRecorder.lastJump.value)
    }

  @Test
  fun `previous restarts the chapter and then goes back chapter by chapter`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(3, 6_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(3, 6_000)

    player.seekTo(player.previousChapterIndex(), 0)
    player.shouldHavePosition(3, 0)

    player.seekTo(player.previousChapterIndex(), 0)
    player.shouldHavePosition(2, 0)

    player.seekTo(player.previousChapterIndex(), 0)
    player.shouldHavePosition(1, 0)

    player.seekTo(player.previousChapterIndex(), 0)
    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `previous goes to the previous chapter when in the 2s window`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(2, 1_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(2, 1_000)

    player.seekTo(player.previousChapterIndex(), 0)
    player.shouldHavePosition(1, 0)

    player.seekTo(1, 1_000)
    player.seekTo(player.previousChapterIndex(), 0)
    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `the chapter marks start in the mark where the book stopped`() = scope.runTest {
    val chapter =
      chapter(
        ChapterMark(startMs = 0, endMs = 11_999, name = null),
        ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
      )
    setMediaItems(
      chapters = listOf(chapter),
      currentChapter = chapter,
      positionInChapter = 15_000,
    )

    player.prepare()
    awaitReady()

    player.shouldHavePosition(1, 3_000)
  }

  @Test
  fun `a chapter mark picked from the list starts at that mark`() = scope.runTest {
    val chapter =
      chapter(
        ChapterMark(startMs = 0, endMs = 11_999, name = null),
        ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
      )
    currentBook = book(listOf(chapter), bookId).update { it.copy(positionInChapter = 15_000) }
    player.setMediaItems(mediaItemProvider.playbackItems(currentBook), 0, 5_000)
    runCurrent()

    player.prepare()
    awaitReady()

    player.shouldHavePosition(0, 5_000)
  }

  @Test
  fun `the settings of the book stay when its chapter marks are set`() = scope.runTest {
    setMediaItems(
      listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))),
      playbackSpeed = 1.5F,
      skipSilence = true,
    )

    player.prepare()
    awaitReady()

    assertEquals(expected = 1.5F, actual = internalPlayer.playbackParameters.speed)
    assertTrue(internalPlayer.skipSilenceEnabled)
  }

  @Test
  fun `after the book ends, tapping a bookmark jumps there and stays paused`() = scope.runTest {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, currentChapter = chapters.last(), positionInChapter = 59_000)
    player.prepare()
    awaitReady()
    player.play()
    player.next()
    TestPlayerRunHelper.advance(internalPlayer).untilState(Player.STATE_ENDED)
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(player.playWhenReady)

    withAppController { app ->
      app.jumpToBookmark(bookId, 20_000, chapters.first().id)
      shadowOf(Looper.getMainLooper()).idle()
      awaitReady()

      player.shouldHavePosition(0, 20_000)
      assertFalse(player.playWhenReady)
      assertEquals(ListeningEvent.Type.BookmarkJump, historyEvents.single().type)
      assertEquals(ListeningEvent.Source.App, historyEvents.single().source)
    }
  }

  @Test
  fun `a seek from the notification after the book ends leaves it paused`() = scope.runTest {
    finishBook()
    withAppController {
      every { commandSourceResolver.current() } returns
        CommandSource(ListeningEvent.Source.Notification)
      sessionController.seekTo(5_000)
      shadowOf(Looper.getMainLooper()).idle()
      awaitReady()
      assertFalse(player.playWhenReady)
      player.shouldHavePosition(1, 5_000)
      assertEquals(ListeningEvent.Type.Seek, historyEvents.single().type)
    }
  }

  @Test
  fun `previous after the book ends starts the last chapter paused`() = scope.runTest {
    finishBook()
    withAppController { app ->
      app.previous(bookId)
      shadowOf(Looper.getMainLooper()).idle()
      awaitReady()
      assertFalse(player.playWhenReady)
      player.shouldHavePosition(1, 0)
    }
  }

  @Test
  fun `choosing a chapter after the book ends leaves it paused`() = scope.runTest {
    finishBook()
    withAppController { app ->
      app.setPosition(bookId, 0, currentBook.chapters.first().id, ListeningEvent.Type.ChapterChange)
      shadowOf(Looper.getMainLooper()).idle()
      awaitReady()
      assertFalse(player.playWhenReady)
      player.shouldHavePosition(0, 0)
    }
  }

  @Test
  fun `jumping back after the book ends leaves it paused`() = scope.runTest {
    finishBook()
    withAppController { app ->
      app.setPosition(bookId, 22_000, currentBook.chapters.last().id, ListeningEvent.Type.JumpBack)
      shadowOf(Looper.getMainLooper()).idle()
      awaitReady()
      assertFalse(player.playWhenReady)
      player.shouldHavePosition(1, 22_000)
    }
  }

  @Test
  fun `a bookmark jump overrides a pending headset skip`() = scope.runTest {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    val interval = CompletableDeferred<Duration>()
    every { seekTimeStore.data } returns flow { emit(interval.await()) }
    withAppController { app ->
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      sessionController.seekToNext()
      runControllerCommands()
      assertEquals(1, player.pendingSeeks)

      every { commandSourceResolver.current() } returns null
      app.jumpToBookmark(bookId, 15_000, chapters.last().id)
      awaitSkip()
      player.shouldHavePosition(1, 15_000)
      interval.complete(20.seconds)
      awaitSkip()

      player.shouldHavePosition(1, 15_000)
      assertEquals(75_000L, currentBook.position)
      assertFalse(player.playWhenReady)
      assertEquals(0, player.pendingSeeks)
      assertEquals(ListeningEvent.Type.BookmarkJump, historyEvents.single().type)
    }
  }

  @Test
  fun `a bookmark jump after pause cancels a delayed auto rewind`() = scope.runTest {
    withPausedBook { app, book ->
      player.seekTo(0, 15_000)
      awaitSkip()
      val rewind = CompletableDeferred<Duration>()
      every { autoRewindAmountStore.data } returns flow { emit(rewind.await()) }
      player.play()
      player.pause()
      runCurrent()
      assertEquals(1, player.pendingSeeks)

      app.jumpToBookmark(book.id, 45_000, book.chapters.first().id)
      awaitSkip()
      assertEquals(45_000L, player.currentPosition)
      assertEquals(0, player.pendingSeeks)
      rewind.complete(5.seconds)
      awaitSkip()

      player.shouldHavePosition(0, 45_000)
      assertEquals(45_000L, currentBook.position)
      assertFalse(player.playWhenReady)
      assertEquals(0, player.pendingSeeks)
    }
  }

  @Test
  fun `a second pause replaces a rewind that still waits for the setting`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    val rewind = CompletableDeferred<Duration>()
    every { autoRewindAmountStore.data } returns flow { emit(rewind.await()) }
    repeat(2) {
      player.play()
      player.pause()
      runCurrent()
    }
    rewind.complete(5.seconds)
    runCurrent()
    player.shouldHavePosition(0, 10_000)
    assertEquals(0, player.pendingSeeks)
  }

  @Test
  fun `two skips right after pause replace only the automatic rewind`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    val skip = CompletableDeferred<Duration>()
    every { seekTimeStore.data } returns flow { emit(skip.await()) }
    val rewind = CompletableDeferred<Duration>()
    every { autoRewindAmountStore.data } returns flow { emit(rewind.await()) }
    player.play()
    player.pause()
    player.seekForward()
    player.seekForward()
    skip.complete(10.seconds)
    rewind.complete(2.seconds)
    runCurrent()
    player.shouldHavePosition(0, 35_000)
    assertEquals(0, player.pendingSeeks)
  }

  @Test
  fun `a delayed auto rewind stays with the original book`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    val delay = CompletableDeferred<Duration>()
    every { autoRewindAmountStore.data } returns flow { emit(delay.await()) }
    player.play()
    player.pause()
    runCurrent()
    assertEquals(1, player.pendingSeeks)
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 30_000, bookId = BookId("second"))
    player.prepare()
    awaitReady()
    player.shouldHavePosition(0, 30_000)
    delay.complete(5.seconds)
    runCurrent()
    player.shouldHavePosition(0, 30_000)
  }

  @Test
  fun `end of chapter sleep timer pauses at start of next chapter mark`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 1_000, name = null),
          ChapterMark(startMs = 1_000, endMs = 2_000, name = null),
        ),
      ),
    )

    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    TestPlayerRunHelper.play(internalPlayer).untilPlayWhenReadyIs(false)

    player.shouldHavePosition(1, 0)
    assertFalse(player.playWhenReady)
    assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
  }

  @Test
  fun `end of chapter sleep timer pauses at start of normal file chapter`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(ChapterMark(startMs = 0, endMs = 1_000, name = null)),
        chapter(ChapterMark(startMs = 0, endMs = 1_000, name = null)),
      ),
    )

    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    TestPlayerRunHelper.play(internalPlayer).untilPlayWhenReadyIs(false)

    player.shouldHavePosition(1, 0)
    assertFalse(player.playWhenReady)
    assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
  }

  @Test
  fun `end of chapter sleep timer keeps a finished book at its end`() = scope.runTest {
    setMediaItems(listOf(chapter(ChapterMark(startMs = 0, endMs = 10_000, name = null))))
    autoRewindAmountStore.updateData { 5.seconds }

    player.seekTo(0, 9_000)
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    TestPlayerRunHelper.play(internalPlayer).untilPlayWhenReadyIs(false)
    shadowOf(Looper.getMainLooper()).idle()

    player.shouldHavePosition(0, player.duration)
  }

  @Test
  fun `end of chapter sleep timer records once where it paused`() = scope.runTest {
    val chapter =
      chapter(
        ChapterMark(startMs = 0, endMs = 1_000, name = null),
        ChapterMark(startMs = 1_000, endMs = 2_000, name = null),
      )
    setMediaItems(listOf(chapter))

    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    TestPlayerRunHelper.play(internalPlayer).untilPlayWhenReadyIs(false)
    shadowOf(Looper.getMainLooper()).idle()
    advanceUntilIdle()

    assertEquals(
      expected = listOf(ListeningEvent.Type.SleepTimerEnded to ListeningEvent.Source.SleepTimer),
      actual = historyEvents.map { it.type to it.source },
    )
    assertEquals(
      expected = PlaybackPosition(bookId, chapter.id, 1_000),
      actual = historyEvents.single().let { PlaybackPosition(it.bookId, it.chapterId, it.time) },
    )
  }

  @Test
  fun `paused, seeking to the last chapter turns off the chapter timer only at the end`() =
    scope.runTest {
      setMediaItems(twoChaptersOfAMinute())
      player.prepare()
      awaitReady()
      sleepTimer.enable(SleepTimerMode.EndOfChapter)

      player.seekTo(1, 59_998)
      runCurrent()
      assertEquals(
        expected = SleepTimerState.Enabled.WithEndOfChapter,
        actual = sleepTimer.state.value,
      )

      player.seekTo(1, 59_999)
      runCurrent()
      assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
    }

  @Test
  fun `paused, seeking to the end of the book keeps a timer with a duration`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute())
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.TimedWithDuration(30.seconds))

    player.seekTo(1, 59_999)
    runCurrent()

    assertEquals(
      expected = SleepTimerState.Enabled.WithDuration(30.seconds),
      actual = sleepTimer.state.value,
    )
  }

  @Test
  fun `end of chapter sleep timer survives skipping to the next chapter`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 4_999, name = null),
          ChapterMark(startMs = 5_000, endMs = 9_999, name = null),
          ChapterMark(startMs = 10_000, endMs = 20_000, name = null),
        ),
      ),
    )
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    player.seekTo(1, 0)
    player.shouldHavePosition(1, 0)
    awaitReady()
    shadowOf(Looper.getMainLooper()).idle()
    scope.advanceUntilIdle()

    assertEquals(
      expected = SleepTimerState.Enabled.WithEndOfChapter,
      actual = sleepTimer.state.value,
    )
  }

  @Test
  fun `end of chapter sleep timer keeps the silence at the end of the chapter`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 9_999, name = null),
          ChapterMark(startMs = 10_000, endMs = 20_000, name = null),
        ),
      ),
    )
    player.setSkipSilenceEnabled(true)
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    TestPlayerRunHelper.play(internalPlayer).untilPositionAtLeast(0, 3_000)
    assertTrue(internalPlayer.skipSilenceEnabled)

    TestPlayerRunHelper.advance(internalPlayer).untilPositionAtLeast(0, 6_000)
    assertFalse(internalPlayer.skipSilenceEnabled)

    TestPlayerRunHelper.advance(internalPlayer).untilPlayWhenReadyIs(false)
    player.shouldHavePosition(1, 0)
    assertTrue(internalPlayer.skipSilenceEnabled)
  }

  @Test
  fun `skip silence stays on at the end of the chapter without the end of chapter sleep timer`() =
    scope.runTest {
      setMediaItems(
        listOf(
          chapter(
            ChapterMark(startMs = 0, endMs = 9_999, name = null),
            ChapterMark(startMs = 10_000, endMs = 20_000, name = null),
          ),
        ),
      )
      player.setSkipSilenceEnabled(true)
      player.prepare()
      awaitReady()

      TestPlayerRunHelper.play(internalPlayer).untilPositionAtLeast(0, 6_000)

      assertTrue(internalPlayer.skipSilenceEnabled)
    }

  @Test
  fun `skip silence comes back in the next chapter when the end of chapter sleep timer was disabled`() =
    scope.runTest {
      setMediaItems(
        listOf(
          chapter(
            ChapterMark(startMs = 0, endMs = 9_999, name = null),
            ChapterMark(startMs = 10_000, endMs = 20_000, name = null),
          ),
        ),
      )
      player.setSkipSilenceEnabled(true)
      player.prepare()
      awaitReady()
      sleepTimer.enable(SleepTimerMode.EndOfChapter)

      TestPlayerRunHelper.play(internalPlayer).untilPositionAtLeast(0, 6_000)
      sleepTimer.disable()
      TestPlayerRunHelper.advance(internalPlayer).untilPositionAtLeast(0, 11_000)

      assertTrue(player.playWhenReady)
      assertTrue(internalPlayer.skipSilenceEnabled)
    }

  @Test
  fun `auto rewind clamps to current chapter start`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    autoRewindAmountStore.updateData { 5.seconds }

    player.seekTo(1, 3_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(1, 3_000)

    player.play()
    player.pause()

    player.shouldHavePosition(1, 0)
  }

  @Test
  fun `seeking back crosses into the previous chapter mark`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )
    player.seekTo(1, 3_000)
    player.prepare()
    awaitReady()

    player.seekBackBy(10.seconds, crossMediaItems = true)

    player.shouldHavePosition(0, 4_999)
  }

  @Test
  fun `seeking back past the start of the book stops at its start`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )
    player.seekTo(1, 3_000)
    player.prepare()
    awaitReady()

    player.seekBackBy(30.seconds, crossMediaItems = true)

    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `pausing while already paused does not rewind again`() = scope.runTest {
    setMediaItems(listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))))
    autoRewindAmountStore.updateData { 5.seconds }

    player.seekTo(0, 15_000)
    player.prepare()
    awaitReady()

    player.play()
    player.pause()
    player.shouldHavePosition(0, 10_000)

    player.pause()
    player.shouldHavePosition(0, 10_000)
  }

  @Test
  fun `pausing without auto rewind does not seek`() = scope.runTest {
    setMediaItems(listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))))
    autoRewindAmountStore.updateData { 0.seconds }

    player.seekTo(0, 15_000)
    player.prepare()
    awaitReady()

    var seeks = 0
    player.addListener(
      object : Player.Listener {
        override fun onPositionDiscontinuity(
          oldPosition: Player.PositionInfo,
          newPosition: Player.PositionInfo,
          reason: Int,
        ) {
          if (reason == Player.DISCONTINUITY_REASON_SEEK) seeks++
        }
      },
    )
    player.play()
    player.pause()
    scope.advanceUntilIdle()
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(0, seeks)
  }

  @Test
  fun `unplugging headphones rewinds`() = scope.runTest {
    setMediaItems(listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))))
    autoRewindAmountStore.updateData { 5.seconds }
    internalPlayer.setHandleAudioBecomingNoisy(true)

    player.seekTo(0, 8_000)
    player.prepare()
    awaitReady()
    player.play()
    TestPlayerRunHelper.advance(internalPlayer).untilPendingCommandsAreFullyHandled()

    ApplicationProvider.getApplicationContext<Context>()
      .sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    TestPlayerRunHelper.advance(internalPlayer).untilPlayWhenReadyIs(false)
    shadowOf(Looper.getMainLooper()).idle()
    val pausedAt = player.currentPosition

    player.shouldHavePosition(0, pausedAt - 5_000)
  }

  @Test
  fun `previous restarts the chapter when outside the 2s window`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(2, 3_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(2, 3_000)

    player.seekTo(player.previousChapterIndex(), 0)
    player.shouldHavePosition(2, 0)

    player.seekTo(2, 1_000)
    player.seekTo(player.previousChapterIndex(), 0)
    player.shouldHavePosition(1, 0)
  }
}
