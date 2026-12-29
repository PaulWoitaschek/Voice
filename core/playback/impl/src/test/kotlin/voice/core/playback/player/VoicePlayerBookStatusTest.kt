package voice.core.playback.player

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.Util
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
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.robolectric.Shadows.shadowOf
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ChapterMark
import voice.core.data.ListeningEvent
import voice.core.data.ReadingProgress
import voice.core.data.repo.withFiles
import voice.core.playback.FileChangeResult
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.history.CommandSource
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.session.currentBookId
import voice.core.playback.session.search.book
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerState

internal class VoicePlayerBookStatusTest : VoicePlayerFixture() {

  @Test
  fun `rewind in the app uses the live end while a save is pending`() =
    rewindFinishedBook(ListeningEvent.Source.App)

  @Test
  fun `rewind on a headset uses the live end while a save is pending`() =
    rewindFinishedBook(ListeningEvent.Source.Headset)

  @Test
  fun `headset play keeps the old end after a scan adds a file`() = scope.runTest {
    finishBook()
    appendChapterAfterFinish()
    withAppController {
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      Util.handlePlayButtonAction(sessionController)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertTrue(player.playWhenReady)
      assertStartedAtPreviousEnd()
      assertEquals(3, player.mediaItemCount)
    }
  }

  @Test
  fun `cold play after a scan appends a file keeps the old end`() = scope.runTest {
    currentBook = book(twoChaptersOfAMinute(), bookId)
    appendChapterAfterFinish()
    withAppController { app ->
      app.playBook(bookId)
      runCurrent()
      awaitReady()
      assertTrue(player.playWhenReady)
      assertEquals(3, player.mediaItemCount)
      assertStartedAtPreviousEnd()
    }
  }

  @Test
  fun `marking a new book current after changing gain sets the speed for Play`() = scope.runTest {
    currentBook = book(oneChapter(), bookId)
    lastPlaybackSpeedStore.updateData { 1.25F }
    withAppController { app ->
      app.setGain(bookId, Decibel(2F))
      runCurrent()
      awaitReady()
      lastPlaybackSpeedStore.updateData { 1.5F }
      app.markBook(bookId, BookCategory.CURRENT)
      awaitReady()
      assertEquals(1.5F, currentBook.content.playbackSpeed)
      assertEquals(1.5F, player.playbackParameters.speed)

      lastPlaybackSpeedStore.updateData { 1.75F }
      app.playBook(bookId)
      runCurrent()
      assertEquals(1.5F, player.playbackParameters.speed)
    }
  }

  @Test
  fun `a reset uses the chapters and speed at the time of the write`() = scope.runTest {
    withPausedBook { app, book ->
      val replacement =
        book(oneChapter(), book.id).update {
          it.copy(playbackSpeed = 1.5F, markedCompletedAt = clock.now(), startedBeforeMark = true)
        }
      beforePositionWrite(book) { currentBook = replacement }

      lastPlaybackSpeedStore.updateData { 1.25F }
      app.markBook(book.id, BookCategory.NOT_STARTED)
      awaitReady()

      assertEquals(replacement.chapters.first().id, currentBook.content.currentChapter)
      assertEquals(0L, currentBook.position)
      assertEquals(1.5F, currentBook.content.playbackSpeed)
      assertNull(currentBook.content.markedCompletedAt)
      assertFalse(currentBook.content.startedBeforeMark)
      assertEquals(startOfTheBook(), player.playbackPosition())
    }
  }

  @Test
  fun `stopping the service during a reset cannot restore chapter two`() = scope.runTest {
    withPausedBook { app, book ->
      player.seekTo(1, 20_000)
      awaitReady()
      runCurrent()
      assertEquals(80_000L, currentBook.position)
      beforePositionWrite(book) {
        activePlayback.detach()
        updater.saveAndRelease()
      }

      app.markBook(book.id, BookCategory.NOT_STARTED)
      runCurrent()

      assertEquals(0L, currentBook.position)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a failed reset still saves the last position on shutdown`() = scope.runTest {
    withPausedBook { app, book ->
      player.seekTo(1, 20_000)
      awaitReady()
      runCurrent()
      currentBook = book
      var fail = true
      coEvery { repository.updateBook(book.id, any()) } answers
        {
          if (fail) {
            fail = false
            activePlayback.detach()
            updater.saveAndRelease()
            throw FileNotFoundException()
          }
          currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
        }

      app.markBook(book.id, BookCategory.NOT_STARTED)
      runCurrent()

      assertEquals(80_000L, currentBook.position)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a prologue added after the reset becomes the start of the new book`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      val first = book.chapters.first().id
      afterPositionWrite(book) {
        val chapters = oneChapter() + book.chapters
        currentBook =
          book.copy(
            chapters = chapters,
            content =
              currentBook.content.withFiles(chapters.map { it.id }, currentBook.content.metadata),
          )
      }

      app.markBook(book.id, BookCategory.NOT_STARTED)
      awaitReady()
      runCurrent()

      val prologue = currentBook.chapters.first().id
      assertEquals(prologue, currentBook.content.currentChapter)
      assertEquals(0L, currentBook.content.positionInChapter)
      assertEquals(PlaybackPosition(book.id, prologue, 0), player.playbackPosition())

      app.setPosition(bookId, 5_000, first)
      awaitSkip()
      assertEquals(PlaybackPosition(book.id, first, 5_000), player.playbackPosition())
    }
  }

  @Test
  fun `a failed reset keeps the old position for the next command`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      beforePositionWrite(book) {
        app.fastForward(bookId)
        runControllerCommands()
        throw FileNotFoundException()
      }

      app.markBook(book.id, BookCategory.NOT_STARTED)
      awaitSkip()
      player.shouldHavePosition(1, 20_000)
      assertTrue(historyEvents.isEmpty())

      app.fastForward(bookId)
      awaitSkip()
      player.shouldHavePosition(1, 22_000)
      assertEquals(82_000L, currentBook.position)
    }
  }

  @Test
  fun `marking finished uses the end of the latest files`() = scope.runTest {
    withPausedBook { app, saved ->
      val longer = book(saved.chapters + oneChapter(), saved.id, positionInChapter = 10_000)
      beforePositionWrite(saved) { currentBook = longer }
      app.markBook(saved.id, BookCategory.FINISHED)
      assertEquals(longer.duration, currentBook.position)
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
    }
  }

  @Test
  fun `a rewind after marking finished moves from the end and reopens the book`() = scope.runTest {
    withPausedBook { app, book ->
      app.markBook(book.id, BookCategory.FINISHED)
      seekTimeStore.updateData { 20.seconds }
      app.rewind(bookId)
      awaitPreparedSkip()
      player.shouldHavePosition(1, player.duration - 20_000)
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
    }
  }

  @Test
  fun `first play and a rewind to zero both keep the book current`() = scope.runTest {
    withPausedBook { _, _ ->
      assertEquals(BookCategory.NOT_STARTED, currentBook.content.status)
      player.play()
      player.pause()
      runCurrent()
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      seekToChapterTwo()
      player.seekTo(0, 0)
      runCurrent()
      assertEquals(0L, currentBook.position)
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
    }
  }

  @Test
  fun `only the actual end finishes a book during playback`() = scope.runTest {
    withPausedBook { _, _ ->
      player.seekTo(1, 58_000)
      awaitReady()
      runCurrent()
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
    }
  }

  @Test
  fun `the old playlist ending cannot finish a newly appended episode`() = scope.runTest {
    withPausedBook { _, book ->
      player.seekTo(1, 58_000)
      awaitReady()
      runCurrent()
      val files = book.chapters + oneChapter()
      currentBook =
        currentBook.copy(
          chapters = files,
          content = currentBook.content.copy(chapters = files.map { it.id }),
        )
      TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()

      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      assertEquals(files.last().id, currentBook.currentChapter.id)
      assertEquals(0L, currentBook.positionInChapter)
    }
  }

  @Test
  fun `a manual finish while playing pauses at the end`() = scope.runTest {
    withPausedBook { app, book ->
      autoRewindAmountStore.updateData { 2.seconds }
      seekToChapterTwo()
      player.play()
      runCurrent()
      currentBook = book
      app.markBook(book.id, BookCategory.FINISHED)
      runCurrent()
      assertFalse(player.playWhenReady)
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
      assertEquals(book.duration, currentBook.position)
      assertTrue(currentBook.content.startedBeforeMark)
    }
  }

  @Test
  fun `marking finished discards a queued seek but keeps a queued gain change`() = scope.runTest {
    withPausedBook { app, book ->
      beforePositionWrite(book) {
        player.seekTo(1, 25_000)
        player.setGain(Decibel(2F))
      }
      app.markBook(book.id, BookCategory.FINISHED)
      awaitReady()
      runCurrent()
      assertTrue(app.savePositionForSync(book.id))
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
      assertEquals(book.duration, currentBook.position)
      assertEquals(2F, currentBook.content.gain)
      player.shouldHavePosition(1, player.duration)
    }
  }

  @Test
  fun `marking current after a manual finish starts at zero`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      app.markBook(book.id, BookCategory.FINISHED)
      app.markBook(book.id, BookCategory.CURRENT)
      awaitReady()
      player.shouldHavePosition(0, 0)
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      assertEquals(0L, currentBook.position)
    }
  }

  @Test
  fun `a bookmark reopens a finished book at the requested position`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      app.markBook(book.id, BookCategory.FINISHED)
      awaitReady()
      assertEquals(BookCategory.FINISHED, currentBook.content.status)

      app.jumpToBookmark(book.id, 20_000, book.chapters.last().id)
      awaitSkip()
      runCurrent()

      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      assertEquals(80_000L, currentBook.position)
    }
  }

  @Test
  fun `marking a paused book finished turns off the chapter timer without a timer event`() =
    scope.runTest {
      withPausedBook { app, book ->
        seekToChapterTwo()
        sleepTimer.enable(SleepTimerMode.EndOfChapter)

        app.markBook(book.id, BookCategory.FINISHED)
        awaitReady()

        assertEquals(SleepTimerState.Disabled, sleepTimer.state.value)
        assertTrue(historyEvents.isEmpty())
      }
    }

  @Test
  fun `marking the selected book finished before playback clears the chapter timer`() =
    scope.runTest {
      withPausedBook { app, book ->
        activePlayback.detach()
        sleepTimer.enable(SleepTimerMode.EndOfChapter)

        app.markBook(book.id, BookCategory.FINISHED)

        assertEquals(SleepTimerState.Disabled, sleepTimer.state.value)
      }
    }

  @Test
  fun `marking a paused book finished keeps a timer with a duration`() = scope.runTest {
    withPausedBook { app, book ->
      sleepTimer.enable(SleepTimerMode.TimedWithDuration(30.seconds))

      app.markBook(book.id, BookCategory.FINISHED)

      assertEquals(SleepTimerState.Enabled.WithDuration(30.seconds), sleepTimer.state.value)
    }
  }

  @Test
  fun `headset play after a manual finish starts at the beginning`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      app.markBook(book.id, BookCategory.FINISHED)
      awaitReady()
      playFromOutside(ListeningEvent.Source.Headset)
      runCurrent()
      assertStartedAtBeginning(ListeningEvent.Source.Headset)
    }
  }

  @Test
  fun `a remote finish keeps the chapter timer set for another book`() = scope.runTest {
    withPausedBook { _, _ ->
      seekToChapterTwo()
      currentBookStore.updateData { BookId("other") }
      sleepTimer.enable(SleepTimerMode.EndOfChapter)
      val remote = currentBook.remoteJump().copy(progress = ReadingProgress.Finished)

      assertTrue(remoteProgress.apply(remote))
      awaitReady()

      player.shouldHavePosition(1, 59_999)
      assertEquals(SleepTimerState.Enabled.WithEndOfChapter, sleepTimer.state.value)
    }
  }

  @Test
  fun `a remote finish moves to the end and restarts on play`() = scope.runTest {
    withPausedBook { _, _ ->
      seekToChapterTwo()
      val remote = currentBook.remoteJump().copy(progress = ReadingProgress.Finished)
      assertTrue(remoteProgress.apply(remote))
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
      assertEquals(currentBook.duration, currentBook.position)
      awaitReady()
      player.shouldHavePosition(1, 59_999)
      playFromOutside(ListeningEvent.Source.Headset)
      runCurrent()
      assertStartedAtBeginning(ListeningEvent.Source.Headset)
    }
  }

  @Test
  fun `marking the loaded book finished keeps another book selected`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      val other = BookId("other")
      currentBookStore.updateData { other }
      sleepTimer.enable(SleepTimerMode.EndOfChapter)

      app.markBook(book.id, BookCategory.FINISHED)
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()

      assertEquals(SleepTimerState.Enabled.WithEndOfChapter, sleepTimer.state.value)
      assertEquals(other, currentBookStore.data.first())
      assertEquals(book.duration, currentBook.position)
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
      player.shouldHavePosition(1, player.duration)
      assertFalse(player.playWhenReady)
      assertEquals(currentBook.content.lastPlayedAt, currentBook.content.markedCompletedAt)
      assertTrue(currentBook.content.startedBeforeMark)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `marking an unloaded book as current uses the default speed and clears its finish`() =
    scope.runTest {
      withPausedBook { app, book ->
        activePlayback.detach()
        lastPlaybackSpeedStore.updateData { 1.5F }
        val beforeFinish = Clock.System.now()
        app.markBook(book.id, BookCategory.FINISHED)
        assertTrue(currentBook.content.lastPlayedAt in beforeFinish..Clock.System.now())
        assertFalse(currentBook.content.startedBeforeMark)
        assertEquals(1.5F, currentBook.content.playbackSpeed)
        assertEquals(book.duration, currentBook.position)
        assertEquals(BookCategory.FINISHED, currentBook.content.status)

        val beforeCurrent = Clock.System.now()
        app.markBook(book.id, BookCategory.CURRENT)
        assertTrue(currentBook.content.lastPlayedAt in beforeCurrent..Clock.System.now())
        assertEquals(0L, currentBook.position)
        assertEquals(BookCategory.CURRENT, currentBook.content.status)
        assertNull(currentBook.content.markedCompletedAt)
        assertFalse(currentBook.content.startedBeforeMark)
        verify(exactly = 0) {
          val _ = app.connection
        }
        assertTrue(historyEvents.isEmpty())
      }
    }

  @Test
  fun `marking current keeps a concurrent change of speed and gain`() = scope.runTest {
    withPausedBook { app, book ->
      beforePositionWrite(book) {
        currentBook = currentBook.update { it.copy(playbackSpeed = 1.75F, gain = 4F) }
        player.seekTo(1, 25_000)
      }
      app.markBook(book.id, BookCategory.CURRENT)
      awaitReady()
      runCurrent()
      assertEquals(0L, currentBook.position)
      assertEquals(1.75F, currentBook.content.playbackSpeed)
      assertEquals(4F, currentBook.content.gain)
      player.shouldHavePosition(0, 0)
    }
  }

  @Test
  fun `a reset does not connect to a stopped service`() = scope.runTest {
    withPausedBook { app, book ->
      activePlayback.detach()
      lastPlaybackSpeedStore.updateData { 1.25F }
      app.markBook(book.id, BookCategory.NOT_STARTED)
      assertEquals(1.25F, currentBook.content.playbackSpeed)
      verify(exactly = 0) {
        val _ = app.connection
      }
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a reset while sync saves a new position keeps the book at the start`() = scope.runTest {
    withPausedBook { app, book ->
      afterPositionWrite(book) { app.markBook(book.id, BookCategory.NOT_STARTED) }

      assertTrue(remoteProgress.apply(book.remoteJump()))
      runCurrent()

      player.shouldHavePosition(0, 0)
      assertEquals(0L, currentBook.position)
      assertFalse(player.playWhenReady)
      assertTrue(historyEvents.none { it.source == ListeningEvent.Source.OtherDevice })
    }
  }

  @Test
  fun `a reset cancels an earlier widget play waiting for a controller`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      val pending = delayConnection(app)
      app.playSelected(bookId, ListeningEvent.Source.Widget)
      runCurrent()
      assertTrue(app.connection.inUse)

      app.markBook(book.id, BookCategory.NOT_STARTED)
      pending.complete(sessionController)
      runControllerCommands()

      player.shouldHavePosition(0, 0)
      assertEquals(0L, currentBook.position)
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `widget play and skip during a reset leave the book paused at the start`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      duringReset(app, book) {
        app.playSelected(bookId, ListeningEvent.Source.Widget)
        app.fastForward(bookId)
        runControllerCommands()
        assertFalse(player.playWhenReady)
      }
      assertFalse(player.playWhenReady)
      awaitSkip()
      player.shouldHavePosition(0, 0)
      assertEquals(0L, currentBook.position)
      assertEquals(ListeningEvent.Type.Seek, historyEvents.single().type)
    }
  }

  @Test
  fun `widget play after a reset starts at chapter one`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      app.markBook(book.id, BookCategory.NOT_STARTED)

      app.playSelected(bookId, ListeningEvent.Source.Widget)
      runControllerCommands()

      assertStartedAtBeginning(ListeningEvent.Source.Widget)
    }
  }

  @Test
  fun `an earlier skip that connects during a reset cannot move the reset book`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      val pending = delayConnection(app)
      app.fastForward(bookId)
      runCurrent()
      duringReset(app, book) {
        pending.complete(sessionController)
        runCurrent()
      }
      awaitSkip()

      player.shouldHavePosition(0, 0)
      assertEquals(0L, currentBook.position)
    }
  }

  @Test
  fun `next immediately after a reset starts chapter two and stays paused`() = scope.runTest {
    withPausedBook { app, book ->
      seekToChapterTwo()
      app.connection.withController {}
      val next = async {
        app.markBook(book.id, BookCategory.NOT_STARTED)
        app.next(bookId)
      }
      runControllerCommands()
      next.await()
      runControllerCommands()
      awaitReady()
      player.shouldHavePosition(1, 0)
      assertEquals(60_000L, currentBook.position)
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `play starts a different book while a reset saves`() = scope.runTest {
    withPausedBook { app, loaded ->
      val other = book(loaded.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      coEvery { repository.updateBook(other.id, any()) } just Runs
      currentBookStore.updateData { other.id }
      duringReset(app, loaded) {
        app.playSelected(other.id)
        runControllerCommands()
        assertEquals(other.id, player.currentBookId())
        assertTrue(player.playWhenReady)
      }
      assertEquals(other.id, player.currentBookId())
      assertTrue(player.playWhenReady)
    }
  }

  @Test
  fun `a reset lets speed and volume changes reach the loaded book`() = scope.runTest {
    withPausedBook { app, book ->
      duringReset(app, book) {
        app.setSpeed(bookId, 1.25F)
        app.setVolume(0.5F)
        runControllerCommands()

        assertEquals(1.25F, player.playbackParameters.speed)
        assertEquals(0.5F, player.volume)
      }
    }
  }

  private fun TestScope.seekToChapterTwo() {
    player.seekTo(1, 20_000)
    awaitReady()
    runCurrent()
    assertEquals(80_000L, currentBook.position)
  }

  private suspend fun TestScope.duringReset(
    app: PlayerControllerImpl,
    book: Book,
    block: () -> Unit,
  ) {
    val finish = CompletableDeferred<Unit>()
    afterPositionWrite(book) { finish.await() }
    val reset = async { app.markBook(book.id, BookCategory.NOT_STARTED) }
    runCurrent()
    try {
      assertFalse(reset.isCompleted)
      assertEquals(0L, currentBook.position)
      block()
    } finally {
      finish.complete(Unit)
    }
    runControllerCommands()
    reset.await()
  }

  @Test
  fun `a reset cancels an earlier skip waiting for a controller`() = scope.runTest {
    withPausedBook { app, book ->
      val pending = delayConnection(app)
      app.fastForward(bookId)
      runCurrent()

      app.markBook(book.id, BookCategory.NOT_STARTED)
      pending.complete(sessionController)
      runControllerCommands()
      player.shouldHavePosition(0, 0)
      assertEquals(0L, currentBook.position)
      assertFalse(player.playWhenReady)
      assertTrue(historyEvents.none { it.type == ListeningEvent.Type.SkipForward })
    }
  }

  @Test
  fun `a reset after a headset skip leaves the book paused at the start`() = scope.runTest {
    withPausedBook { app, book ->
      seekTimeStore.updateData { 20.seconds }
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      player.seekToNext()
      assertEquals(20_000L, player.currentPosition)

      every { commandSourceResolver.current() } returns null
      app.markBook(book.id, BookCategory.NOT_STARTED)
      awaitSkip()
      player.shouldHavePosition(0, 0)
      assertEquals(0L, currentBook.position)
      assertEquals(BookCategory.NOT_STARTED, currentBook.content.status)
      assertFalse(player.playWhenReady)
      assertEquals(
        listOf(ListeningEvent.Type.SkipForward, ListeningEvent.Type.Seek),
        historyEvents.map { it.type },
      )
      assertEquals(ListeningEvent.Source.Headset, historyEvents.first().source)
      assertEquals(20_000L, historyEvents.last().time)
    }
  }

  @Test
  fun `resetting a paused book after opening another book keeps the other book selected`() =
    scope.runTest {
      withPausedBook { app, book ->
        player.seekTo(1, 20_000)
        awaitReady()
        val other = BookId("other")
        currentBookStore.updateData { other }

        app.markBook(book.id, BookCategory.NOT_STARTED)

        assertNull(app.connection.connected)
        assertFalse(app.connection.inUse)
        awaitReady()
        player.shouldHavePosition(0, 0)
        assertEquals(book.id, player.currentBookId())
        assertFalse(player.playWhenReady)
        assertEquals(other, currentBookStore.data.first())
      }
    }

  @Test
  fun `resetting a finished book uses the first chapter from the latest scan`() = scope.runTest {
    val chapters = oneChapter()
    setMediaItems(chapters, positionInChapter = 19_000)
    player.prepare()
    awaitReady()
    TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)
    shadowOf(Looper.getMainLooper()).idle()
    currentBook = book(oneChapter() + chapters, bookId)
    val other = BookId("other")
    currentBookStore.updateData { other }

    withAppController { app ->
      app.markBook(currentBook.id, BookCategory.NOT_STARTED)

      awaitReady()
      assertEquals(startOfTheBook(), player.playbackPosition())
      assertFalse(player.playWhenReady)
      assertEquals(other, currentBookStore.data.first())
    }
  }

  @Test
  fun `resetting a paused book picks up a new first chapter`() = scope.runTest {
    withPausedBook { app, loaded ->
      currentBook = book(oneChapter() + loaded.chapters, loaded.id)

      app.markBook(currentBook.id, BookCategory.NOT_STARTED)

      awaitReady()
      assertEquals(startOfTheBook(), player.playbackPosition())
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `resetting the playing book pauses it at the start and records the seek`() = scope.runTest {
    withPausedBook { app, book ->
      player.seekTo(1, 20_000)
      awaitReady()
      player.play()

      app.markBook(book.id, BookCategory.NOT_STARTED)

      awaitReady()
      player.shouldHavePosition(0, 0)
      assertFalse(player.playWhenReady)
      val jump = historyRecorder.lastJump.value
      assertEquals(ListeningEvent.Type.Seek, jump?.type)
      assertEquals(PlaybackPosition(book.id, book.chapters.last().id, 20_000), jump?.from)
      assertEquals(PlaybackPosition(book.id, book.chapters.first().id, 0), jump?.to)
    }
  }

  @Test
  fun `resetting another book keeps the loaded book at its position`() = scope.runTest {
    withPausedBook { app, loaded ->
      player.seekTo(1, 20_000)
      awaitReady()

      var other = book(oneChapter(), positionInChapter = 5_000)
      coEvery { repository.updateBook(other.id, any()) } answers
        {
          other = other.update(secondArg<(BookContent) -> BookContent>())
        }
      app.markBook(other.id, BookCategory.NOT_STARTED)
      assertEquals(0L, other.position)

      player.shouldHavePosition(1, 20_000)
      assertEquals(loaded.id, player.currentBookId())
      assertFalse(player.playWhenReady)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a remote jump after playback ends accepts a different decoder duration`() = scope.runTest {
    withAppController {
      finishBook()
      runCurrent()
      val old = currentBook.chapters
      currentBook =
        currentBook.copy(chapters = listOf(old.first(), old.last().copy(duration = 60_008)))

      assertTrue(remoteProgress.apply(currentBook.remoteJump()))
      awaitReady()
      player.shouldHavePosition(1, 20_000)
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      assertEquals(80_000L, currentBook.position)
    }
  }

  @Test
  fun `an append after playback ends accepts a different decoder duration`() = scope.runTest {
    withAppController {
      finishBook()
      runCurrent()
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
      val old = currentBook.chapters
      currentBook =
        currentBook.copy(chapters = listOf(old.first(), old.last().copy(duration = 60_008)))

      val result =
        coordinator.changeFiles(setOf(bookId)) {
          val content = currentBook.content
          val files = currentBook.chapters + twoChaptersOfAMinute().first()
          currentBook =
            currentBook.copy(
              chapters = files,
              content = content.withFiles(files.map { it.id }, content.metadata),
            )
          true
        }

      assertEquals(FileChangeResult.Saved, result)
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      assertEquals(120_008L, currentBook.position)
    }
  }

  private fun appendChapterAfterFinish() {
    val finished =
      currentBook.content.copy(
        status = BookCategory.FINISHED,
        currentChapter = currentBook.chapters.last().id,
        positionInChapter = currentBook.chapters.last().duration,
      )
    val chapters = currentBook.chapters + twoChaptersOfAMinute().first()
    currentBook =
      currentBook.copy(
        chapters = chapters,
        content = finished.withFiles(chapters.map { it.id }, finished.metadata),
      )
    assertEquals(BookCategory.CURRENT, currentBook.content.status)
    assertEquals(120_000L, currentBook.position)
  }

  private fun assertStartedAtBeginning(source: ListeningEvent.Source) {
    val play = historyEvents.single { it.type == ListeningEvent.Type.Play }
    assertEquals(source, play.source)
    assertEquals(currentBook.chapters.first().id, play.chapterId)
    assertEquals(0L, play.time)
    assertEquals(0, player.currentMediaItemIndex)
    assertTrue(player.playWhenReady)
    assertEquals(BookCategory.CURRENT, currentBook.content.status)
    assertEquals(0L, currentBook.position)
  }

  private fun assertStartedAtPreviousEnd() {
    val play = historyEvents.single { it.type == ListeningEvent.Type.Play }
    val position = currentBook.content.chapters.indexOf(play.chapterId) * 60_000L + play.time
    assertTrue(position in 119_999L..120_001L)
  }

  private fun rewindFinishedBook(source: ListeningEvent.Source) = scope.runTest {
    finishBook()
    withAppController { app ->
      seekTimeStore.updateData { 20.seconds }
      if (source == ListeningEvent.Source.App) {
        app.rewind(bookId)
      } else {
        every { commandSourceResolver.current() } returns CommandSource(source)
        sessionController.seekToPrevious()
      }
      awaitPreparedSkip()
      assertEquals(ListeningEvent.Type.SkipBack, historyEvents.single().type)
      assertEquals(source, historyEvents.single().source)
      player.shouldHavePosition(1, player.duration - 20_000)
      assertFalse(player.playWhenReady)
    }
  }

  private fun TestScope.finishBeforeLengthCorrection() {
    finishBook()
    val previous = currentBook.chapters.last()
    val longer = previous.copy(duration = 80_000)
    currentBook =
      book(currentBook.chapters.dropLast(1) + longer, bookId).update {
        it.copy(
          status = BookCategory.FINISHED,
          currentChapter = previous.id,
          positionInChapter = 59_000,
        )
      }
  }

  @Test
  fun `headset play after a scan corrects the length restarts the finished book`() = scope.runTest {
    finishBeforeLengthCorrection()
    withAppController {
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      Util.handlePlayButtonAction(sessionController)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertStartedAtBeginning(ListeningEvent.Source.Headset)
    }
  }

  @Test
  fun `app play after a scan corrects the length restarts the finished book`() = scope.runTest {
    finishBeforeLengthCorrection()
    withAppController { app ->
      app.playSelected(bookId)
      runCurrent()
      assertStartedAtBeginning(ListeningEvent.Source.App)
    }
  }

  @Test
  fun `play after a scan adds a file keeps the previous end`() = scope.runTest {
    finishBook()
    appendChapterAfterFinish()
    withAppController { app ->
      app.playSelected(bookId)
      runControllerCommands()
      assertStartedAtPreviousEnd()
      assertTrue(player.playWhenReady)
    }
  }

  @Test
  fun `widget then app Play during one load record only the widget start`() = scope.runTest {
    finishBook()
    withAppController { app ->
      coordinator.writeRemotePositions {
        app.playSelected(bookId, ListeningEvent.Source.Widget)
        app.playSelected(bookId, ListeningEvent.Source.App)
        runCurrent()
      }
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertEquals(ListeningEvent.Type.Play, historyEvents.single().type)
      assertEquals(ListeningEvent.Source.Widget, historyEvents.single().source)
      assertEquals(ListeningEvent.Source.Widget, playPlaces.single())
    }
  }

  @Test
  fun `play from the widget restarts a finished book and counts once`() =
    restartBook(ListeningEvent.Source.Widget)

  @Test
  fun `play from a headset restarts a finished book and counts once`() =
    restartBook(ListeningEvent.Source.Headset)

  private fun restartBook(source: ListeningEvent.Source) = scope.runTest {
    withAppController { app ->
      finishBook()
      runCurrent()
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
      if (source == ListeningEvent.Source.Widget) {
        app.playSelected(bookId, source)
      } else {
        every { commandSourceResolver.current() } returns CommandSource(source)
        Util.handlePlayButtonAction(sessionController)
      }
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertStartedAtBeginning(source)
      assertEquals(source, playPlaces.single())
      assertEquals(ListeningEvent.Type.Play, historyEvents.single().type)
    }
  }

  @Test
  fun `at the end of the book, play starts the book again from its start`() = scope.runTest {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, currentChapter = chapters[1], positionInChapter = 60_000)
    player.prepare()
    awaitReady()

    player.play()

    player.shouldHavePosition(0, 0)
    TestPlayerRunHelper.advance(internalPlayer).untilPosition(0, 1_000)
    assertTrue(player.isPlaying)
  }

  @Test
  fun `at the end of the book, play on headphones or in the notification starts the book again from its start`() =
    scope.runTest {
      setMediaItems(twoChaptersOfAMinute())
      player.seekTo(1, 58_000)
      player.prepare()
      awaitReady()
      TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)
      shadowOf(Looper.getMainLooper()).idle()

      Util.handlePlayButtonAction(player)

      player.shouldHavePosition(0, 0)
      TestPlayerRunHelper.advance(internalPlayer).untilPosition(0, 1_000)
      assertTrue(player.isPlaying)
    }

  @Test
  fun `at the end of the book, play from the car right after the book loads starts the book again from its start`() =
    scope.runTest {
      val chapters = twoChaptersOfAMinute()
      setMediaItems(chapters, currentChapter = chapters[1], positionInChapter = 60_000)
      player.prepare()

      Util.handlePlayButtonAction(player)

      player.shouldHavePosition(0, 0)
      awaitReady()
      shadowOf(Looper.getMainLooper()).idle()
      assertTrue(player.isPlaying)
    }

  @Test
  fun `chapters in one file, at the end of the book, play starts the book again from its start`() =
    scope.runTest {
      val book = listOf(twelveChapters())
      setMediaItems(book, currentChapter = book[0], positionInChapter = 31_000)
      player.prepare()
      awaitReady()

      player.play()

      player.shouldHavePosition(0, 0)
    }

  @Test
  fun `playing, a jump to the end of the book and play keep the place at the end`() =
    scope.runTest {
      setMediaItems(twoChaptersOfAMinute())
      player.prepare()
      awaitReady()
      player.play()

      player.seekTo(1, 59_999)
      player.play()

      player.shouldHavePosition(1, 59_999)
    }

  @Test
  fun `pausing a finished book keeps it at its end`() = scope.runTest {
    setMediaItems(listOf(chapter(ChapterMark(startMs = 0, endMs = 10_000, name = null))))
    autoRewindAmountStore.updateData { 5.seconds }

    player.seekTo(0, 9_000)
    player.prepare()
    awaitReady()
    TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)

    player.pause()
    shadowOf(Looper.getMainLooper()).idle()

    player.shouldHavePosition(0, player.duration)
  }
}
