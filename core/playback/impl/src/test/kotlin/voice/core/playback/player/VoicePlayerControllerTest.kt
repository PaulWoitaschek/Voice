package voice.core.playback.player

import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.session.MediaController
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.verify
import java.io.FileNotFoundException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.robolectric.Shadows.shadowOf
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ListeningEvent
import voice.core.data.MarkData
import voice.core.playback.FileChangeResult
import voice.core.playback.MediaControllerConnection
import voice.core.playback.history.CommandSource
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.session.currentBookId
import voice.core.playback.session.search.book
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerState

internal class VoicePlayerControllerTest : VoicePlayerFixture() {

  @Test
  fun `a failed initial speed save leaves Play available for a retry`() = scope.runTest {
    currentBook =
      book(oneChapter(), bookId).update {
        it.copy(lastPlayedAt = Instant.fromEpochMilliseconds(0), playbackSpeed = 1F)
      }
    lastPlaybackSpeedStore.updateData { 1.5F }
    var fail = true
    coEvery { repository.updateBook(bookId, any()) } answers
      {
        if (fail) throw FileNotFoundException()
        currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
      }
    withAppController { app ->
      app.playBook(bookId)
      runCurrent()
      assertFalse(player.playWhenReady)
      assertTrue(historyEvents.isEmpty())
      fail = false
      app.playBook(bookId)
      runCurrent()
      awaitReady()
      assertTrue(player.playWhenReady)
      assertEquals(1.5F, player.playbackParameters.speed)
    }
  }

  @Test
  fun `a widget can retry a skip that lost the service`() = scope.runTest {
    withPausedBook { app, book ->
      val wait = delayConnection(app)
      val command = async { app.withBook(book.id) { fastForward(ListeningEvent.Source.Widget) } }
      runCurrent()
      assertFalse(command.isCompleted)
      activePlayback.detach()
      wait.complete(sessionController)
      command.await()
      activePlayback.attach()
      app.withBook(book.id) { fastForward(ListeningEvent.Source.Widget) }
      awaitSkip()
      player.shouldHavePosition(0, 2_000)
      assertEquals(ListeningEvent.Source.Widget, historyEvents.single().source)
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `renaming a server chapter keeps the live position and the chapter timer`() = scope.runTest {
    val id = BookId("abs://item/account/story")
    setMediaItems(oneChapter(), bookId = id, positionInChapter = 5_000)
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)
    withAppController { app ->
      val file = currentBook.chapters.single()
      player.play()
      runCurrent()
      assertTrue(player.isPlaying)
      val before = internalPlayer.currentPosition
      val edited = file.copy(markData = listOf(MarkData(0, "Opening"), MarkData(4_000, "Next")))
      currentBook = book(listOf(edited), id)
      coEvery { repository.get(id) } answers { currentBook }
      app.refreshSeries(id)
      runCurrent()
      assertEquals(2, player.mediaItemCount)
      assertTrue(player.isPlaying)
      assertEquals(before, internalPlayer.currentPosition)
      player.shouldHavePosition(1, before - 4_000)
      assertEquals(SleepTimerState.Enabled.WithEndOfChapter, sleepTimer.state.value)
    }
  }

  @Test
  fun `a server chapter edit keeps the result of a headset skip`() = scope.runTest {
    val id = BookId("abs://item/account/story")
    setMediaItems(oneChapter(), bookId = id, positionInChapter = 5_000)
    player.prepare()
    awaitReady()
    withAppController { app ->
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      player.seekToNext()
      assertEquals(7_000L, player.currentPosition)
      val edited = currentBook.chapters.single().copy(markData = listOf(MarkData(0, "Opening")))
      currentBook = book(listOf(edited), id)
      coEvery { repository.get(id) } answers { currentBook }
      app.refreshSeries(id)
      awaitSkip()
      player.shouldHavePosition(0, 7_000)
    }
  }

  @Test
  fun `series refresh keeps the live position and ignores a detached service`() = scope.runTest {
    val id = BookId("podcast://series/story")
    setMediaItems(oneChapter(), bookId = id, positionInChapter = 5_000)
    player.prepare()
    awaitReady()
    withAppController { app ->
      val start = currentBook
      currentBook = book(start.chapters + oneChapter(), id)
      coEvery { repository.get(id) } answers { currentBook }
      app.refreshSeries(id)
      runCurrent()
      assertEquals(2, player.mediaItemCount)
      player.shouldHavePosition(0, 5_000)

      coEvery { repository.get(id) } answers
        {
          activePlayback.detach()
          start
        }
      app.refreshSeries(id)
      runCurrent()
      assertEquals(2, player.mediaItemCount)
    }
  }

  @Test
  fun `cold Play starts without reading either interval`() = scope.runTest {
    currentBook = book(oneChapter(), bookId)

    withAppController { app ->
      app.playBook(bookId)
      runCurrent()
      awaitReady()
      runControllerCommands()
      assertTrue(player.playWhenReady)
      assertEquals(ListeningEvent.Type.Play, historyEvents.single().type)
      verify(exactly = 0) {
        val _ = seekTimeStore.value
        val _ = autoRewindAmountStore.value
        val _ = seekTimeStore.data
        val _ = autoRewindAmountStore.data
      }
    }
  }

  @Test
  fun `first Play uses the latest speed after changing Skip Silence`() = scope.runTest {
    currentBook = book(oneChapter(), bookId)
    lastPlaybackSpeedStore.updateData { 1.25F }
    withAppController { app ->
      app.skipSilence(bookId, true)
      runCurrent()
      awaitReady()
      runCurrent()
      assertTrue(currentBook.content.skipSilence)
      assertEquals(0L, currentBook.position)
      assertEquals(Instant.fromEpochMilliseconds(0), currentBook.content.lastPlayedAt)
      assertEquals(1F, currentBook.content.playbackSpeed)
      assertEquals(1.25F, app.livePlaybackState(bookId)?.playbackSpeed)

      lastPlaybackSpeedStore.updateData { 1.5F }
      app.playBook(bookId)
      runCurrent()
      assertTrue(player.playWhenReady)
      assertEquals(1.5F, player.playbackParameters.speed)
      assertEquals(1.5F, currentBook.content.playbackSpeed)
    }
  }

  @Test
  fun `first sync and Play keep the speed set through the media session after Skip Silence`() =
    scope.runTest {
      currentBook = book(oneChapter(), bookId)
      lastPlaybackSpeedStore.updateData { 1.25F }
      withAppController { app ->
        app.skipSilence(bookId, true)
        runCurrent()
        awaitReady()
        sessionController.playbackParameters = PlaybackParameters(1.75F)
        runControllerCommands()
        assertEquals(1.75F, player.playbackParameters.speed)
        assertTrue(remoteProgress.apply(currentBook.remoteJump(10_000)))
        awaitReady()
        assertEquals(1.75F, currentBook.content.playbackSpeed)
        sessionController.play()
        runControllerCommands()
        assertTrue(player.playWhenReady)
        assertEquals(1.75F, player.playbackParameters.speed)
      }
    }

  @Test
  fun `Play keeps a change to normal speed while the last speed still updates`() = scope.runTest {
    currentBook = book(oneChapter(), bookId)
    lastPlaybackSpeedStore.updateData { 1.75F }
    withAppController { app ->
      app.skipSilence(bookId, true)
      runCurrent()
      awaitReady()
      assertEquals(1.75F, player.playbackParameters.speed)
      player.setPlaybackSpeed(1F)
      player.play()
      runCurrent()
      assertEquals(1F, player.playbackParameters.speed)
      assertEquals(1F, currentBook.content.playbackSpeed)
      assertEquals(1F, lastPlaybackSpeedStore.value)
    }
  }

  @Test
  fun `a skip after changing gain saves the speed even if the first write failed`() =
    scope.runTest {
      currentBook = book(oneChapter(), bookId)
      lastPlaybackSpeedStore.updateData { 1.5F }
      withAppController { app ->
        app.setGain(bookId, Decibel(2F))
        runCurrent()
        awaitReady()
        assertEquals(1F, currentBook.content.playbackSpeed)
        beforePositionWrite(currentBook) { throw FileNotFoundException() }
        app.fastForward(bookId)
        awaitPreparedSkip()
        assertEquals(0L, currentBook.position)
        app.fastForward(bookId)
        awaitPreparedSkip()
        assertFalse(player.playWhenReady)
        assertEquals(4_000L, currentBook.position)
        assertEquals(1.5F, currentBook.content.playbackSpeed)
      }
    }

  @Test
  fun `cold Play saves the default speed and builds the playlist only once`() = scope.runTest {
    currentBook =
      book(oneChapter(), bookId).update {
        it.copy(lastPlayedAt = Instant.fromEpochMilliseconds(0), positionInChapter = 0)
      }
    lastPlaybackSpeedStore.updateData { 1.75F }
    withAppController { app ->
      app.playBook(bookId)
      runCurrent()
      awaitReady()
      runCurrent()
      assertEquals(1.75F, currentBook.content.playbackSpeed)
      assertEquals(1.75F, player.playbackParameters.speed)
      assertEquals(ListeningEvent.Source.App, historyEvents.single().source)
      verify(exactly = 1) {
        val _ = mediaItemProvider.mediaItemsWithStartPosition(any())
      }
    }
  }

  @Test
  fun `cold Play after completion saves the start and uses the book speed`() = scope.runTest {
    currentBook =
      book(twoChaptersOfAMinute(), bookId).update {
        it.copy(
          lastPlayedAt = clock.now(),
          currentChapter = it.chapters.last(),
          status = BookCategory.FINISHED,
          playbackSpeed = 1.25F,
        )
      }
    lastPlaybackSpeedStore.updateData { 1.75F }
    withAppController { app ->
      app.playBook(bookId)
      runCurrent()
      awaitReady()
      runCurrent()
      assertEquals(1.25F, player.playbackParameters.speed)
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      assertEquals(0L, currentBook.position)
      assertEquals(0L, historyEvents.single().time)
      verify(exactly = 1) {
        val _ = mediaItemProvider.mediaItemsWithStartPosition(any())
      }
    }
  }

  @Test
  fun `cold skip loads one playlist and records one skip without starting playback`() =
    scope.runTest {
      currentBook = book(oneChapter(), bookId).update { it.copy(positionInChapter = 0) }
      withAppController { app ->
        app.fastForward(bookId)
        awaitPreparedSkip()
        assertEquals(ListeningEvent.Type.SkipForward, historyEvents.single().type)
        player.shouldHavePosition(0, 2_000)
        assertFalse(player.playWhenReady)
        verify(exactly = 1) {
          val _ = mediaItemProvider.mediaItemsWithStartPosition(any())
        }
      }
    }

  @Test
  fun `skipping forward after a playback error leaves the book paused`() =
    skipAfterError(ListeningEvent.Source.App)

  @Test
  fun `next on a headset after a playback error leaves the book paused`() =
    skipAfterError(ListeningEvent.Source.Headset)

  @Test
  fun `next after a playback error leaves the next chapter paused`() = scope.runTest {
    failAtTwentySeconds()
    withAppController { app ->
      app.next(bookId)
      shadowOf(Looper.getMainLooper()).idle()
      awaitReady()
      assertFalse(player.playWhenReady)
      player.shouldHavePosition(1, 0)
    }
  }

  @Test
  fun `restoring timer volume after an error waits for play to retry`() = scope.runTest {
    failAtTwentySeconds()
    player.volume = 0.5F
    withAppController { app ->
      app.setVolume(1F)
      shadowOf(Looper.getMainLooper()).idle()
      assertEquals(1F, player.volume)
      assertEquals(Player.STATE_IDLE, player.playbackState)
      player.shouldHavePosition(0, 20_000)
      app.playPause(bookId)
      assertRetriedAtTwentySeconds(ListeningEvent.Source.App)
    }
  }

  @Test
  fun `play in the app retries at the live position after an error`() =
    retryAfterError(ListeningEvent.Source.App)

  @Test
  fun `play on a headset retries at the live position after an error`() =
    retryAfterError(ListeningEvent.Source.Headset)

  private fun retryAfterError(source: ListeningEvent.Source) = scope.runTest {
    failAtTwentySeconds()
    withAppController { app ->
      if (source == ListeningEvent.Source.App) {
        app.playPause(bookId)
      } else {
        every { commandSourceResolver.current() } returns CommandSource(source)
        Util.handlePlayButtonAction(sessionController)
      }
      assertRetriedAtTwentySeconds(source)
    }
  }

  private fun TestScope.assertRetriedAtTwentySeconds(source: ListeningEvent.Source) {
    runControllerCommands()
    TestPlayerRunHelper.advance(player).untilState(Player.STATE_READY)
    runCurrent()
    val play = historyEvents.single()
    assertEquals(ListeningEvent.Type.Play, play.type)
    assertEquals(source, play.source)
    assertEquals(currentBook.chapters.first().id, play.chapterId)
    assertEquals(20_000L, play.time)
    assertEquals(0, player.currentMediaItemIndex)
    assertTrue(player.isPlaying)
  }

  private suspend fun TestScope.failAtTwentySeconds() {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 12_000)
    seekTimeStore.updateData { 20.seconds }
    player.prepare()
    TestPlayerRunHelper.play(internalPlayer).untilPosition(0, 20_000)
    val _ =
      internalPlayer
        .createMessage { _, _ ->
          throw ExoPlaybackException.createForSource(
            FileNotFoundException(),
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
          )
        }
        .send()
    val _ = TestPlayerRunHelper.advance(player).untilPlayerError()
    assertEquals(20_000L, player.currentPosition)
    assertEquals(Player.STATE_IDLE, player.playbackState)
    assertTrue(player.playWhenReady)
    assertEquals(12_000L, currentBook.position)
  }

  private fun skipAfterError(source: ListeningEvent.Source) = scope.runTest {
    failAtTwentySeconds()
    withAppController { app ->
      if (source == ListeningEvent.Source.App) {
        app.fastForward(bookId)
      } else {
        every { commandSourceResolver.current() } returns CommandSource(source)
        sessionController.seekToNext()
      }
      awaitPreparedSkip()
      assertEquals(ListeningEvent.Type.SkipForward, historyEvents.single().type)
      assertEquals(source, historyEvents.single().source)
      player.shouldHavePosition(0, 40_000)
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `pause cancels a headset restart that still waits for the book`() = scope.runTest {
    finishBook()
    val read = CompletableDeferred<Book>()
    coEvery { repository.get(bookId) } coAnswers { read.await() }
    playFromOutside(ListeningEvent.Source.Headset)
    assertTrue(player.hasPendingSeek)

    player.pause()
    assertFalse(player.hasPendingSeek)
    read.complete(currentBook)
    runCurrent()

    assertFalse(player.hasPendingSeek)
    assertFalse(player.playWhenReady)
    assertEquals(Player.STATE_ENDED, player.playbackState)
    assertTrue(plays.isEmpty())
  }

  @Test
  fun `early headset skips do not move the book when seeking becomes available`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 55_000)
    every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
    seekTimeStore.updateData { 10.seconds }
    player.prepare()
    assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    player.seekToNext()
    player.seekToPrevious()
    assertFalse(player.hasPendingSeek)
    awaitSkip()
    player.shouldHavePosition(0, 55_000)
    assertTrue(historyEvents.isEmpty())
    verify(exactly = 0) {
      val _ = seekTimeStore.value
    }
  }

  @Test
  fun `a new playlist for the same book cancels a headset restart`() = replaceDuringRestart(bookId)

  @Test fun `switching books cancels a headset restart`() = replaceDuringRestart(BookId("other"))

  private fun replaceDuringRestart(nextBook: BookId) = scope.runTest {
    finishBook()
    player.pause()
    val old = currentBook
    val read = CompletableDeferred<Book>()
    coEvery { repository.get(bookId) } coAnswers { read.await() }
    playFromOutside(ListeningEvent.Source.Headset)
    assertTrue(player.hasPendingSeek)
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 30_000, bookId = nextBook)
    assertFalse(player.hasPendingSeek)
    player.prepare()
    awaitReady()
    read.complete(old)
    runCurrent()
    assertEquals(nextBook, player.currentBookId())
    player.shouldHavePosition(0, 30_000)
    assertFalse(player.playWhenReady)
    assertTrue(plays.isEmpty())
  }

  @Test
  fun `settings follow the loaded book after another book is selected`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute())
    currentBookStore.updateData { BookId("other") }
    player.setPlaybackSpeed(1.25F)
    player.setGain(Decibel(2F))
    player.setSkipSilenceEnabled(true)
    runCurrent()
    assertEquals(1.25F, currentBook.content.playbackSpeed)
    assertEquals(2F, currentBook.content.gain)
    assertTrue(currentBook.content.skipSilence)
  }

  @Test
  fun `a file change waits for the book that plays and leaves other books free`() = scope.runTest {
    withPausedBook { _, book ->
      player.play()
      assertEquals(
        FileChangeResult.Deferred,
        coordinator.changeFiles(setOf(book.id)) { error("playing") },
      )
      assertEquals(FileChangeResult.Saved, coordinator.changeFiles(setOf(BookId("other"))) { true })
      assertTrue(player.playWhenReady)
      assertEquals(book.id, player.currentBookId())
    }
  }

  @Test
  fun `new lengths use the paused position and ignore a late save from the old playlist`() =
    scope.runTest {
      withPausedBook { _, book ->
        player.seekTo(1, 20_000)
        awaitReady()
        runCurrent()
        currentBook = book

        val result =
          coordinator.changeFiles(setOf(book.id)) {
            assertEquals(80_000L, currentBook.position)
            currentBook = currentBook.update { it.copy(positionInChapter = 30_000) }
            updater.onPlaybackStateChanged(Player.STATE_IDLE)
            true
          }
        runCurrent()

        assertEquals(FileChangeResult.Saved, result)
        assertEquals(30_000L, currentBook.content.positionInChapter)
        awaitReady()
        player.shouldHavePosition(1, 30_000L)
        assertFalse(player.playWhenReady)
      }
    }

  @Test
  fun `a failed save of the latest position keeps the old files`() = scope.runTest {
    withPausedBook { _, book ->
      player.seekTo(1, 20_000)
      awaitReady()
      runCurrent()
      currentBook = book
      coEvery { repository.updateBook(book.id, any()) } throws FileNotFoundException()

      val result = coordinator.changeFiles(setOf(book.id)) { error("stale position") }

      assertEquals(FileChangeResult.Rejected, result)
      assertEquals(book.id, player.currentBookId())
      player.shouldHavePosition(1, 20_000)
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `a headset Play during a file change starts from the new place`() = scope.runTest {
    withPausedBook { _, book ->
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      val committed = CompletableDeferred<Unit>()
      val save = async {
        coordinator.changeFiles(setOf(book.id)) {
          committed.await()
          currentBook = book.update {
            it.copy(status = BookCategory.CURRENT, positionInChapter = 25_000)
          }
          true
        }
      }
      runCurrent()
      player.play()
      committed.complete(Unit)
      assertEquals(FileChangeResult.Saved, save.await())
      runCurrent()
      awaitReady()
      assertTrue(player.playWhenReady)
      assertEquals(25_000L, historyEvents.single().time)
      assertEquals(ListeningEvent.Source.Headset, historyEvents.single().source)
    }
  }

  @Test
  fun `each headset skip during a file change keeps the interval from its key press`() =
    scope.runTest {
      withPausedBook { _, book ->
        every { commandSourceResolver.current() } returns
          CommandSource(ListeningEvent.Source.Headset)
        seekTimeStore.updateData { 10.seconds }
        val result =
          coordinator.changeFiles(setOf(book.id)) {
            player.seekToNext()
            seekTimeStore.updateData { 20.seconds }
            player.seekToNext()
            currentBook = book.update {
              it.copy(status = BookCategory.CURRENT, positionInChapter = 5_000)
            }
            true
          }

        assertEquals(FileChangeResult.Saved, result)
        advanceTimeBy(6.seconds)
        awaitSkip()
        player.shouldHavePosition(0, 35_000)
        assertEquals(35_000L, currentBook.position)
        assertEquals(listOf(5_000L, 15_000L), historyEvents.map { it.time })
        assertFalse(player.playWhenReady)
      }
    }

  @Test
  fun `two skips during a file change can cross into an unloaded file`() =
    skipAcrossFiles(save = true)

  @Test
  fun `two skips can cross into an unloaded file when the file change fails`() =
    skipAcrossFiles(save = false)

  private fun skipAcrossFiles(save: Boolean) = scope.runTest {
    holdLastFile = true
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 55_000)
    player.prepare()
    awaitReady()
    seekTimeStore.updateData { 10.seconds }
    withAppController {
      val result =
        coordinator.changeFiles(setOf(bookId)) {
          player.seekToNext()
          player.seekToNext()
          save
        }
      assertEquals(if (save) FileChangeResult.Saved else FileChangeResult.Rejected, result)
      RobolectricUtil.runMainLooperUntil { player.currentMediaItemIndex == 1 }
      lastSource.setAllowPreparation(true)
      awaitSkip()
      player.shouldHavePosition(1, 10_000)
    }
  }

  @Test
  fun `a bookmark during replacement cancels an earlier skip and keeps Play`() = scope.runTest {
    withPausedBook { app, book ->
      val result =
        coordinator.changeFiles(setOf(book.id)) {
          player.seekToNext()
          true
        }
      assertEquals(FileChangeResult.Saved, result)
      player.play()
      app.jumpToBookmark(book.id, 15_000, book.chapters.last().id)
      runCurrent()
      assertTrue(player.playWhenReady)
      player.shouldHavePosition(1, 15_000)
    }
  }

  @Test
  fun `only the headset skip accepted before the changed files start loading takes effect`() =
    scope.runTest {
      withPausedBook { _, book ->
        every { commandSourceResolver.current() } returns
          CommandSource(ListeningEvent.Source.Headset)
        seekTimeStore.updateData { 10.seconds }
        val result =
          coordinator.changeFiles(setOf(book.id)) {
            player.seekToNext()
            currentBook = book.update {
              it.copy(status = BookCategory.CURRENT, positionInChapter = 5_000)
            }
            true
          }
        assertEquals(FileChangeResult.Saved, result)
        player.seekToNext()
        awaitSkip()
        player.shouldHavePosition(0, 15_000)
        assertEquals(15_000L, currentBook.position)
        assertEquals(5_000L, historyEvents.single().time)
        assertFalse(player.hasPendingSeek)
      }
    }

  @Test
  fun `a headset skip while saving respects an unseekable replacement`() =
    skipOnUnseekableReplacement(chapter = 0, position = 5_000)

  @Test
  fun `Next cannot finish an unseekable replacement`() =
    skipOnUnseekableReplacement(chapter = 1, position = 55_000)

  private fun skipOnUnseekableReplacement(chapter: Int, position: Long) = scope.runTest {
    withPausedBook { _, book ->
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      seekTimeStore.updateData { 10.seconds }
      val replacement = book.update {
        it.copy(
          status = BookCategory.CURRENT,
          currentChapter = book.chapters[chapter].id,
          positionInChapter = position,
        )
      }
      val result =
        coordinator.changeFiles(setOf(book.id)) {
          player.seekToNext()
          seekable = false
          currentBook = replacement
          true
        }
      assertEquals(FileChangeResult.Saved, result)
      awaitSkip()
      assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
      player.shouldHavePosition(chapter, position)
      assertEquals(replacement.position, currentBook.position)
    }
  }

  @Test
  fun `two Next presses after loading take effect before Pause`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 21_000)
    seekTimeStore.updateData { 20.seconds }
    player.prepare()
    awaitReady()
    player.play()
    player.seekToNext()
    player.seekToNext()
    player.pause()
    awaitSkip()
    player.shouldHavePosition(1, 0)
    assertFalse(player.playWhenReady)
    assertFalse(player.hasPendingSeek)
  }

  @Test
  fun `a jump to the default position supersedes a skip accepted during a file change`() =
    scope.runTest {
      withPausedBook { _, book ->
        val result =
          coordinator.changeFiles(setOf(book.id)) {
            player.seekToNext()
            currentBook = book.update {
              it.copy(status = BookCategory.CURRENT, positionInChapter = 5_000)
            }
            true
          }
        assertEquals(FileChangeResult.Saved, result)
        assertTrue(player.hasPendingSeek)
        player.seekToDefaultPosition()
        awaitSkip()
        player.shouldHavePosition(0, 0)
        assertFalse(player.hasPendingSeek)
      }
    }

  @Test
  fun `Previous before Play during a file change moves back from the end of the book`() =
    scope.runTest {
      withPausedBook { _, book ->
        every { commandSourceResolver.current() } returns
          CommandSource(ListeningEvent.Source.Headset)
        val result =
          coordinator.changeFiles(setOf(book.id)) {
            player.seekToPrevious()
            player.play()
            currentBook = book.update {
              it.copy(
                status = BookCategory.FINISHED,
                currentChapter = book.chapters.last().id,
                positionInChapter = 60_000,
              )
            }
            true
          }
        assertEquals(FileChangeResult.Saved, result)
        awaitSkip()
        assertTrue(player.playWhenReady)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(57_999L, historyEvents.single { it.type == ListeningEvent.Type.Play }.time)
      }
    }

  @Test
  fun `Pause while loading supersedes Play accepted after a skip during a file change`() =
    scope.runTest {
      withPausedBook { _, book ->
        seekTimeStore.updateData { 10.seconds }
        val result =
          coordinator.changeFiles(setOf(book.id)) {
            player.seekToNext()
            player.play()
            true
          }
        assertEquals(FileChangeResult.Saved, result)
        player.pause()
        awaitSkip()
        assertFalse(player.playWhenReady)
        player.shouldHavePosition(0, 8_000)
      }
    }

  @Test
  fun `a bookmark supersedes a headset skip before the new file allows seeking`() = scope.runTest {
    withPausedBook { app, book ->
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      val result =
        coordinator.changeFiles(setOf(book.id)) {
          player.seekToNext()
          true
        }
      assertEquals(FileChangeResult.Saved, result)
      assertTrue(player.hasPendingSeek)
      every { commandSourceResolver.current() } returns null
      app.jumpToBookmark(book.id, 15_000, book.chapters.last().id)
      runCurrent()
      assertFalse(player.hasPendingSeek)
      awaitSkip()
      player.shouldHavePosition(1, 15_000)
      assertEquals(75_000L, currentBook.position)
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `a direct seek during replacement follows the chapter through new marks`() = scope.runTest {
    withPausedBook { _, book ->
      val result =
        coordinator.changeFiles(setOf(book.id)) {
          player.seekTo(0, 25_000)
          val first =
            book.chapters
              .first()
              .copy(markData = listOf(MarkData(0, "One"), MarkData(10_000, "Two")))
          currentBook = book.copy(chapters = listOf(first, book.chapters.last()))
          true
        }
      assertEquals(FileChangeResult.Saved, result)
      awaitReady()
      runCurrent()
      player.shouldHavePosition(1, 15_000)
      assertEquals(25_000L, currentBook.position)
    }
  }

  @Test
  fun `a file change retires a jump only when it replaces that book`() = scope.runTest {
    withPausedBook { _, book ->
      val from = PlaybackPosition(book.id, book.chapters.last().id, 10_000)
      historyRecorder.record(
        ListeningEvent.Type.Seek,
        ListeningEvent.Source.App,
        from,
        startOfTheBook(),
      )
      val jump = checkNotNull(historyRecorder.lastJump.value)
      assertEquals(FileChangeResult.Saved, coordinator.changeFiles(setOf(BookId("other"))) { true })
      assertEquals(FileChangeResult.Rejected, coordinator.changeFiles(setOf(book.id)) { false })
      assertEquals(jump, historyRecorder.lastJump.value)
      assertEquals(FileChangeResult.Saved, coordinator.changeFiles(setOf(book.id)) { true })
      assertNull(historyRecorder.lastJump.value)
    }
  }

  @Test
  fun `service release during the final read cannot restore the old position`() = scope.runTest {
    withPausedBook { _, book ->
      val result =
        coordinator.changeFiles(setOf(book.id)) {
          currentBook = book.update {
            it.copy(status = BookCategory.CURRENT, positionInChapter = 25_000)
          }
          coEvery { repository.get(book.id) } answers
            {
              activePlayback.detach()
              updater.saveAndRelease()
              currentBook
            }
          true
        }
      runCurrent()
      assertEquals(FileChangeResult.Saved, result)
      assertEquals(25_000L, currentBook.position)
    }
  }

  @Test
  fun `a car queue selection follows the requested file through replacement`() = scope.runTest {
    withPausedBook { _, book ->
      val result =
        coordinator.changeFiles(setOf(book.id)) {
          player.seekToDefaultPosition(1)
          val first =
            book.chapters
              .first()
              .copy(markData = listOf(MarkData(0, "One"), MarkData(10_000, "Two")))
          currentBook = book.copy(chapters = listOf(first, book.chapters.last()))
          true
        }
      assertEquals(FileChangeResult.Saved, result)
      awaitReady()
      runCurrent()
      player.shouldHavePosition(2, 0)
    }
  }

  @Test
  fun `a rejected file change keeps the paused playlist`() = scope.runTest {
    withPausedBook { _, book ->
      assertEquals(FileChangeResult.Rejected, coordinator.changeFiles(setOf(book.id)) { false })
      assertEquals(book.id, player.currentBookId())
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `a screen follows a paused seek and service shutdown without connecting`() = scope.runTest {
    withPausedBook { app, book ->
      val state = app.livePlaybackStateFlow(book.id).stateIn(backgroundScope)
      assertEquals(0L, state.value?.positionMs)
      player.seekTo(0, 25_000)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertEquals(25_000L, state.value?.positionMs)
      assertEquals(state.value, app.livePlaybackState(book.id))
      activePlayback.detach()
      runCurrent()
      assertNull(state.value)
      verify(exactly = 0) {
        val _ = app.connection
      }
    }
  }

  @Test
  fun `playback and live progress continue after the widget controller disconnects`() =
    scope.runTest {
      withPausedBook { app, book ->
        val state = app.livePlaybackStateFlow(book.id).stateIn(backgroundScope)
        app.playSelected(bookId, ListeningEvent.Source.Widget)
        assertTrue(player.playWhenReady)
        TestPlayerRunHelper.advance(internalPlayer).untilPosition(0, 100)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        advanceTimeBy(5.seconds)
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(sessionController.isConnected)
        assertTrue(player.playWhenReady)
        val before = requireNotNull(state.value).positionMs
        TestPlayerRunHelper.advance(internalPlayer).untilPosition(0, 1_000)
        advanceTimeBy(250)
        runCurrent()
        assertTrue(requireNotNull(state.value).positionMs > before)
        assertEquals(player.currentPosition, state.value?.positionMs)
      }
    }

  @Test
  fun `a delayed shortcut does not start a later selection`() = scope.runTest {
    withPausedBook { app, first ->
      val other = BookId("other")
      currentBookStore.updateData { other }
      app.playSelected(first.id)
      runControllerCommands()
      assertFalse(player.playWhenReady)
      assertEquals(other, currentBookStore.data.first())
      verify(exactly = 0) {
        val _ = app.connection
      }
    }
  }

  @Test
  fun `opening a book without a service needs no connection`() = scope.runTest {
    withPausedBook { app, first ->
      activePlayback.detach()
      val other = book(first.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      app.openBook(other.id)
      runCurrent()
      assertEquals(other.id, currentBookStore.data.first())
      verify(exactly = 0) {
        val _ = app.connection
      }
    }
  }

  @Test
  fun `opening a book that a scan hides before selection keeps the paused book selected`() =
    scope.runTest {
      withPausedBook { app, first ->
        app.openBook(bookHiddenBeforeSelection(first))
        runCurrent()
        assertEquals(first.id, currentBookStore.data.first())
      }
    }

  @Test
  fun `playing a book that a scan hides before selection leaves the first book playing`() =
    scope.runTest {
      withPausedBook { app, first ->
        player.play()
        shadowOf(Looper.getMainLooper()).idle()
        app.playBook(bookHiddenBeforeSelection(first))
        runControllerCommands()
        assertEquals(first.id, currentBookStore.data.first())
        assertEquals(first.id, player.currentBookId())
        assertTrue(player.playWhenReady)
      }
    }

  @Test
  fun `resuming while opening another book preserves the playing book`() = scope.runTest {
    withPausedBook { app, first ->
      val other = book(first.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      beforeSelection = { player.play() }

      app.openBook(other.id)
      runCurrent()

      assertEquals(first.id, currentBookStore.data.first())
      assertTrue(player.playWhenReady)
    }
  }

  @Test
  fun `a service that disconnects during Play cannot select another book`() = scope.runTest {
    withPausedBook { app, first ->
      val other = book(first.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      beforeSelection = { activePlayback.detach() }

      app.playBook(other.id)
      runControllerCommands()

      assertEquals(first.id, currentBookStore.data.first())
      assertFalse(player.playWhenReady)
    }
  }

  private fun bookHiddenBeforeSelection(first: Book): BookId {
    var target = book(first.chapters, BookId("target"))
    coEvery { repository.get(target.id) } answers { target }
    beforeSelection = { target = target.update { it.copy(isActive = false) } }
    return target.id
  }

  @Test
  fun `the latest play request wins during connection`() = scope.runTest {
    withPausedBook { app, first ->
      val second = book(first.chapters, BookId("second"))
      val last = book(first.chapters, BookId("last"))
      for (other in listOf(second, last)) {
        coEvery { repository.get(other.id) } returns other
        coEvery { repository.updateBook(other.id, any()) } just Runs
      }
      val pending = delayConnection(app)
      app.playPause(second.id)
      runCurrent()
      app.playPause(last.id)
      runCurrent()
      app.playSelected(first.id)
      runCurrent()
      pending.complete(sessionController)
      runControllerCommands()
      awaitSkip()

      assertEquals(last.id, currentBookStore.data.first())
      assertEquals(last.id, player.currentBookId())
      assertTrue(player.playWhenReady)
      assertTrue(historyEvents.none { it.bookId == second.id })
    }
  }

  @Test
  fun `opening a different book cannot redirect the sleep timer`() = scope.runTest {
    withPausedBook { app, first ->
      player.seekTo(0, 20_000)
      awaitReady()
      TestPlayerRunHelper.play(internalPlayer).untilPosition(0, 20_100)
      val other = BookId("other")
      currentBookStore.updateData { other }
      shadowOf(Looper.getMainLooper()).idle()
      app.setVolume(0.5F)
      app.pauseWithRewind(2.seconds)
      runControllerCommands()
      awaitSkip()
      assertEquals(first.id, player.currentBookId())
      assertEquals(0.5F, player.volume)
      assertFalse(player.playWhenReady)
      assertTrue(player.currentPosition in 16_000L..16_500L)
      assertEquals(other, currentBookStore.data.first())
      app.resumeLoadedBook()
      runControllerCommands()
      assertEquals(first.id, player.currentBookId())
      assertTrue(player.playWhenReady)
    }
  }

  @Test
  fun `the loaded book can pause after a scan hides it`() = scope.runTest {
    withPausedBook { app, first ->
      player.play()
      shadowOf(Looper.getMainLooper()).idle()
      coEvery { repository.get(first.id) } returns null
      currentBookStore.updateData { null }
      app.playPause(first.id)
      runControllerCommands()
      assertFalse(player.playWhenReady)
      assertNull(currentBookStore.data.first())
    }
  }

  @Test
  fun `settings reach the requested player after switching books`() = scope.runTest {
    withPausedBook { app, first ->
      val other = book(first.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      var saved = other.content
      coEvery { repository.updateBook(other.id, any()) } coAnswers
        {
          saved = secondArg<(BookContent) -> BookContent>()(saved)
        }
      app.setGain(other.id, Decibel(3F))
      app.skipSilence(other.id, true)
      runControllerCommands()
      awaitSkip()
      assertEquals(other.id, player.currentBookId())
      assertEquals(3F, saved.gain)
      assertTrue(saved.skipSilence)
      assertEquals(0F, currentBook.content.gain)
      assertFalse(currentBook.content.skipSilence)
    }
  }

  @Test
  fun `opening another book changes only an idle selection`() = scope.runTest {
    withPausedBook { app, first ->
      val other = book(first.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      player.play()
      app.openBook(other.id)
      runCurrent()
      assertEquals(first.id, currentBookStore.data.first())
      assertTrue(player.playWhenReady)

      player.pause()
      app.openBook(other.id)
      runCurrent()
      assertEquals(other.id, currentBookStore.data.first())
      assertEquals(first.id, player.currentBookId())
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `play on another book switches to it instead of pausing it`() = scope.runTest {
    withPausedBook { app, first ->
      val other = book(first.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      coEvery { repository.updateBook(other.id, any()) } just Runs
      player.play()
      shadowOf(Looper.getMainLooper()).idle()
      app.playPause(other.id)
      runControllerCommands()
      awaitSkip()
      assertEquals(other.id, currentBookStore.data.first())
      assertEquals(other.id, player.currentBookId())
      assertTrue(player.playWhenReady)
      app.playPause(other.id)
      runControllerCommands()
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `commands cannot follow the selection to another book while connecting`() = scope.runTest {
    withPausedBook { app, _ ->
      val pending = CompletableDeferred<MediaController>()
      every { app.connection } returns MediaControllerConnection(backgroundScope) { pending }
      app.fastForward(bookId)
      app.previous(bookId)
      app.next(bookId)
      app.setSpeed(bookId, 1.25F)
      runCurrent()
      val other = BookId("other")
      currentBookStore.updateData { other }
      setMediaItems(twoChaptersOfAMinute(), positionInChapter = 30_000, bookId = other)
      coEvery { repository.get(other) } returns currentBook
      awaitReady()
      shadowOf(Looper.getMainLooper()).idle()
      pending.complete(sessionController)
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      player.shouldHavePosition(0, 30_000)
      assertEquals(1F, player.playbackParameters.speed)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `changing only the speed after a cold start keeps the saved position and time`() =
    scope.runTest {
      val saved =
        book(twoChaptersOfAMinute(), bookId).update {
          it.copy(
            status = BookCategory.CURRENT,
            positionInChapter = 5_000,
            lastPlayedAt = Instant.fromEpochSeconds(1),
          )
        }
      currentBook = saved
      withAppController { app ->
        app.setSpeed(bookId, 1.25F)
        runControllerCommands()
        awaitReady()
        player.shouldHavePosition(0, 5_000)
        assertEquals(1.25F, player.playbackParameters.speed)
        updater.saveAndRelease()
        runCurrent()
        assertEquals(saved.content.copy(playbackSpeed = 1.25F), currentBook.content)
      }
    }

  @Test
  fun `changing only the speed of a finished audio series keeps it finished`() = scope.runTest {
    val id = BookId("podcast://series/story")
    currentBookStore.updateData { id }
    val saved =
      book(twoChaptersOfAMinute(), id).update {
        it.copy(
          status = BookCategory.FINISHED,
          currentChapter = it.chapters.last(),
          lastPlayedAt = clock.now(),
        )
      }
    currentBook = saved
    coEvery { repository.get(id) } answers { currentBook }

    withAppController { app ->
      app.setSpeed(id, 1.25F)
      runControllerCommands()
      awaitReady()
      updater.saveAndRelease()
      runCurrent()
      assertEquals(saved.content.copy(playbackSpeed = 1.25F), currentBook.content)
    }
  }

  @Test
  fun `choosing a chapter from the car saves the requested place in a finished book`() =
    scope.runTest {
      val saved =
        book(twoChaptersOfAMinute(), bookId).update {
          it.copy(status = BookCategory.FINISHED, currentChapter = it.chapters.last())
        }
      currentBook = saved
      withAppController {
        every { commandSourceResolver.current() } answers
          {
            session.controllerForCurrentRequest?.let { CommandSource(ListeningEvent.Source.Car) }
          }
        sessionController.setMediaItems(mediaItemProvider.playbackItems(saved), 1, 5000)
        runControllerCommands()
        assertEquals(BookCategory.CURRENT, currentBook.content.status)
        assertEquals(65_000L, currentBook.position)
        assertTrue(currentBook.content.lastPlayedAt > saved.content.lastPlayedAt)
      }
    }

  @Test
  fun `changing speed after a book ends keeps its time and leaves the next book paused`() =
    scope.runTest {
      finishBook()
      currentBook = currentBook.update {
        it.copy(positionInChapter = 60_000, lastPlayedAt = Instant.fromEpochSeconds(1))
      }
      val finished = currentBook
      withAppController { app ->
        val other = book(currentBook.chapters, BookId("other"))
        coEvery { repository.get(other.id) } returns other
        coEvery { repository.updateBook(other.id, any()) } just Runs
        assertTrue(player.playWhenReady)
        app.setSpeed(other.id, 1.25F)
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        awaitReady()
        assertEquals(other.id, activePlayback.position()?.bookId)
        assertFalse(player.playWhenReady)
        assertEquals(finished, currentBook)
      }
    }
}
