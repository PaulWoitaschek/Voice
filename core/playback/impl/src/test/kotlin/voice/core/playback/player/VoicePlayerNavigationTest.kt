package voice.core.playback.player

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.test.utils.FakeMediaPeriod
import androidx.media3.test.utils.robolectric.RobolectricUtil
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
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.robolectric.Shadows.shadowOf
import voice.core.data.BookCategory
import voice.core.data.ChapterMark
import voice.core.data.ListeningEvent
import voice.core.playback.FileChangeResult
import voice.core.playback.PlayerController
import voice.core.playback.PlayerControllerImpl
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
  fun `after the book ends, fast forward in the app keeps it completed`() =
    assertBookStaysCompleted {
      it.fastForward(bookId)
    }

  @Test
  fun `after the book ends, fast forward from automation keeps it completed`() =
    assertBookStaysCompleted {
      it.withBook(bookId) { fastForward(ListeningEvent.Source.Widget) }
    }

  @Test
  fun `after the book ends, next in the app keeps it completed`() = assertBookStaysCompleted {
    it.next(bookId)
  }

  @Test
  fun `after the book ends, next through the media session keeps it completed`() =
    assertBookStaysCompleted {
      assertTrue(sessionController.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
      sessionController.seekToNext()
    }

  private fun assertBookStaysCompleted(command: suspend (PlayerControllerImpl) -> Unit) =
    scope.runTest {
      withAppController { app ->
        finishBook()
        runControllerCommands()
        assertTrue(app.savePositionForSync(bookId))
        assertEquals(BookCategory.FINISHED, currentBook.content.status)

        command(app)
        runControllerCommands()
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(internalPlayer)
        runControllerCommands()

        assertTrue(app.savePositionForSync(bookId))
        assertEquals(BookCategory.FINISHED, currentBook.content.status)
        assertFalse(player.isPlaying)
        assertEquals(Player.STATE_ENDED, player.playbackState)
        player.shouldHavePosition(1, 59_999)
      }
    }

  @Test
  fun `a headset skip cannot move a later bookmark while the interval flow is still loading`() =
    scope.runTest {
      val chapters = twoChaptersOfAMinute()
      seekTimeStore.updateData { 20.seconds }
      setMediaItems(chapters, positionInChapter = 15_000)
      player.prepare()
      awaitReady()
      val interval = CompletableDeferred<Duration>()
      every { seekTimeStore.data } returns flow { emit(interval.await()) }
      val loading = async { seekTimeStore.data.first() }
      runCurrent()
      assertFalse(loading.isCompleted)

      withAppController { app ->
        every { commandSourceResolver.current() } returns
          CommandSource(ListeningEvent.Source.Headset)
        sessionController.seekToNext()
        runControllerCommands()
        player.shouldHavePosition(0, 35_000)
        every { commandSourceResolver.current() } returns null
        app.jumpToBookmark(bookId, 15_000, chapters.last().id)
        awaitSkip()
        player.shouldHavePosition(1, 15_000)

        interval.complete(20.seconds)
        assertEquals(20.seconds, loading.await())
        awaitSkip()
        player.shouldHavePosition(1, 15_000)
        assertEquals(75_000L, currentBook.position)
        assertFalse(player.playWhenReady)
        assertEquals(ListeningEvent.Source.Headset, historyEvents.first().source)
        assertEquals(35_000L, historyEvents.last().time)
      }
    }

  @Test
  fun `headset skips use the saved interval and pick up the next edit immediately`() =
    scope.runTest {
      seekTimeStore.updateData { 17.seconds }
      setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
      player.prepare()
      awaitReady()
      withAppController {
        every { commandSourceResolver.current() } returns
          CommandSource(ListeningEvent.Source.Headset)
        sessionController.seekToNext()
        awaitSkip()
        player.shouldHavePosition(0, 32_000)

        seekTimeStore.updateData { 10.seconds }
        sessionController.seekToNext()
        awaitSkip()
        player.shouldHavePosition(0, 42_000)
        assertFalse(player.playWhenReady)
      }
    }

  @Test
  fun `headset Next respects an unseekable chapter even during a file change`() = scope.runTest {
    seekable = false
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
    assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
    withAppController {
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      sessionController.seekToNext()
      awaitSkip()
      player.shouldHavePosition(0, 15_000)

      val result =
        coordinator.changeFiles(setOf(bookId)) {
          player.seekToNext()
          true
        }
      assertEquals(FileChangeResult.Saved, result)
      awaitSkip()
      player.shouldHavePosition(0, 15_000)
      assertEquals(15_000L, currentBook.position)
    }
  }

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

  private suspend fun TestScope.startAfterEpisodeWithoutDuration() {
    val (first, last) = twoChaptersOfAMinute()
    val middle = oneChapter().single().copy(duration = 0, markData = emptyList())
    heldChapter = middle.copy(duration = 60_000)
    seekTimeStore.updateData { 20.seconds }
    setMediaItems(listOf(first, middle, last), currentChapter = last, positionInChapter = 5_000)
    player.prepare()
    awaitReady()
  }

  @Test
  fun `rewind uses the previous episode's duration when the feed omits it`() = scope.runTest {
    startAfterEpisodeWithoutDuration()

    withAppController { app ->
      app.rewind(bookId)
      advanceTimeBy(6.seconds)
      runControllerCommands()
      assertTrue(sessionController.isConnected)
      heldSource.setPeriodDefersOnPreparedCallback(true)
      heldSource.setAllowPreparation(true)
      RobolectricUtil.runMainLooperUntil {
        player.duration == 59_999L && heldSource.createdMediaPeriods.isNotEmpty()
      }
      advanceTimeBy(6.seconds)
      runControllerCommands()
      player.shouldHavePosition(1, 44_999)
      assertTrue(sessionController.isConnected)
      app.rewind(bookId)
      advanceTimeBy(6.seconds)
      runControllerCommands()
      assertTrue(sessionController.isConnected)
      (heldSource.lastCreatedActiveMediaPeriod as FakeMediaPeriod).setPreparationComplete()
      awaitPreparedSkip()

      player.shouldHavePosition(1, 24_999)
      assertFalse(player.playWhenReady)
      assertFalse(player.hasPendingSeek)
      advanceTimeBy(5.seconds)
      runControllerCommands()
      assertFalse(sessionController.isConnected)

      player.play()
      TestPlayerRunHelper.advance(internalPlayer).untilPositionAtLeast(1, 25_999)
      assertTrue(player.isPlaying)
    }
  }

  @Test
  fun `a jump while the previous episode loads cancels the rewind and keeps playing`() =
    scope.runTest {
      startAfterEpisodeWithoutDuration()
      player.play()
      player.seekToPrevious()
      assertTrue(player.hasPendingSeek)

      player.seekTo(2, 15_000)
      assertFalse(player.hasPendingSeek)
      heldSource.setAllowPreparation(true)
      awaitPreparedSkip()

      assertTrue(player.playWhenReady)
      assertEquals(2, player.currentMediaItemIndex)
      assertTrue(player.currentPosition >= 15_000)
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
  fun `probe next while paused finishes the book`() =
    checkPausedSkip(39_999, 59_999, BookCategory.FINISHED) { it.next(bookId) }

  @Test
  fun `probe skipping exactly to the end while paused finishes the book`() =
    checkPausedSkip(39_999, 59_999, BookCategory.FINISHED) { it.fastForward(bookId) }

  @Test
  fun `probe skipping past the end while paused finishes the book`() =
    checkPausedSkip(49_999, 59_999, BookCategory.FINISHED) { it.fastForward(bookId) }

  @Test
  fun `probe next from the session while paused finishes the book`() =
    checkPausedSkip(39_999, 59_999, BookCategory.FINISHED) { sessionController.seekToNext() }

  @Test
  fun `probe skipping to one millisecond before the end while paused keeps the book current`() =
    checkPausedSkip(39_998, 59_998, BookCategory.CURRENT) { it.fastForward(bookId) }

  @Test
  fun `probe a bookmark at the final mark end keeps the paused book current`() =
    checkPausedSkip(39_999, 59_999, BookCategory.CURRENT) {
      it.jumpToBookmark(bookId, 59_999, currentBook.currentChapter.id)
    }

  @Test
  fun `probe sync can reopen a book at the end of a paused skip`() = scope.runTest {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, currentChapter = chapters.last(), positionInChapter = 39_999)
    player.prepare()
    awaitReady()
    withAppController { app ->
      app.next(bookId)
      awaitPreparedSkip()
      assertEquals(BookCategory.FINISHED, currentBook.content.status)

      assertTrue(remoteProgress.apply(currentBook.remoteJump(59_999)))
      app.fastForward(bookId)
      awaitPreparedSkip()
      updater.flushPositionNow()
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
    }
  }

  @Test
  fun `probe a file change after a paused skip to the end keeps the book finished`() =
    scope.runTest {
      val chapters = listOf(twelveChapters())
      setMediaItems(chapters, positionInChapter = 16_000)
      player.prepare()
      awaitReady()
      withAppController { app ->
        app.next(bookId)
        awaitPreparedSkip()
        app.fastForward(bookId)
        awaitPreparedSkip()

        assertEquals(FileChangeResult.Saved, coordinator.changeFiles(setOf(bookId)) { true })
        assertEquals(BookCategory.FINISHED, currentBook.content.status)
      }
    }

  private fun checkPausedSkip(
    start: Long,
    target: Long,
    status: BookCategory,
    skip: (PlayerController) -> Unit,
  ) = scope.runTest {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, currentChapter = chapters.last(), positionInChapter = start)
    seekTimeStore.updateData { 20.seconds }
    player.prepare()
    awaitReady()

    withAppController { app ->
      skip(app)
      runControllerCommands()
      TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(internalPlayer)
      runControllerCommands()

      assertFalse(player.isPlaying)
      assertFalse(player.playWhenReady)
      assertTrue(app.savePositionForSync(bookId))
      player.shouldHavePosition(1, target)
      assertEquals(status, currentBook.content.status)
    }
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
  fun `a bookmark jump after pause keeps the exact position`() = scope.runTest {
    withPausedBook { app, book ->
      player.seekTo(0, 15_000)
      awaitSkip()
      player.play()
      player.pause()
      assertTrue(player.hasPendingSeek)

      app.jumpToBookmark(book.id, 45_000, book.chapters.first().id)
      awaitSkip()
      player.shouldHavePosition(0, 45_000)
      assertEquals(45_000L, currentBook.position)
      assertFalse(player.playWhenReady)
      assertFalse(player.hasPendingSeek)
    }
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
    assertFalse(player.hasPendingSeek)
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
