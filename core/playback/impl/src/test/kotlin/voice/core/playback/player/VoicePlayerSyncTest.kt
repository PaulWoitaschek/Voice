package voice.core.playback.player

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import java.io.FileNotFoundException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.robolectric.Shadows.shadowOf
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ChapterMark
import voice.core.data.ListeningEvent
import voice.core.data.MarkData
import voice.core.data.ReadingProgress
import voice.core.playback.FileChangeResult
import voice.core.playback.LoadedProgressResult
import voice.core.playback.MediaControllerConnection
import voice.core.playback.history.CommandSource
import voice.core.playback.misc.Decibel
import voice.core.playback.session.search.book

internal class VoicePlayerSyncTest : VoicePlayerFixture() {

  @Test
  fun `the player and history wait until the position is saved`() = scope.runTest {
    withPausedBook { _, book ->
      val commit = CompletableDeferred<Unit>()
      var writing = false
      coEvery { repository.updateBook(book.id, any()) } coAnswers
        {
          val updated = currentBook.update(secondArg<(BookContent) -> BookContent>())
          writing = true
          commit.await()
          currentBook = updated
        }
      val result = async { remoteProgress.apply(book.remoteJump()) }
      runCurrent()
      try {
        assertTrue(writing)
        assertFalse(result.isCompleted)
        assertEquals(0, internalPlayer.currentMediaItemIndex)
        assertEquals(0L, internalPlayer.currentPosition)
        assertEquals(1F, internalPlayer.playbackParameters.speed)
        assertTrue(historyEvents.isEmpty())
      } finally {
        commit.complete(Unit)
      }

      assertTrue(result.await())
      runCurrent()
      awaitReady()
      player.shouldHavePosition(1, 20_000)
      assertEquals(80_000L, currentBook.position)
      assertEquals(1F, internalPlayer.playbackParameters.speed)
      assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
    }
  }

  @Test
  fun `a disk error after validation leaves the player and history untouched`() = scope.runTest {
    withPausedBook { _, book ->
      coEvery { repository.updateBook(book.id, any()) } answers
        {
          val candidate = currentBook.update(secondArg<(BookContent) -> BookContent>())
          assertEquals(80_000L, candidate.position)
          throw android.database.sqlite.SQLiteFullException()
        }
      assertFalse(remoteProgress.apply(book.remoteJump()))
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      player.shouldHavePosition(0, 0)
      assertEquals(1F, internalPlayer.playbackParameters.speed)
      assertTrue(historyEvents.isEmpty())
      assertEquals(book, currentBook)
      updater.saveAndRelease()
      coVerify(exactly = 1) { repository.updateBook(book.id, any()) }
    }
  }

  @Test
  fun `a paused book that disappears before the write gets no confirmation or jump`() =
    scope.runTest {
      withPausedBook { _, book ->
        coEvery { repository.updateBook(book.id, any()) } just Runs

        assertFalse(remoteProgress.apply(book.remoteJump()))

        coVerify(exactly = 1) { repository.updateBook(book.id, any()) }
        player.shouldHavePosition(0, 0)
        assertTrue(historyEvents.isEmpty())
      }
    }

  @Test
  fun `cancelling sync before validation leaves the book and player untouched`() = scope.runTest {
    withPausedBook { _, book ->
      val lock = CompletableDeferred<Unit>()
      coEvery { repository.updateBook(book.id, any()) } coAnswers
        {
          lock.await()
          currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
        }
      val sync = async { remoteProgress.apply(book.remoteJump()) }
      runCurrent()
      sync.cancel()
      lock.complete(Unit)
      sync.join()
      assertEquals(book, currentBook)
      player.shouldHavePosition(0, 0)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `pause during a commit keeps the visible position even without a player callback`() =
    scope.runTest {
      withPausedBook { _, book ->
        afterPositionWrite(book) { player.pause() }
        assertTrue(remoteProgress.apply(book.remoteJump()))
        runCurrent()
        player.shouldHavePosition(0, 0)
        assertEquals(0L, currentBook.position)
        assertTrue(historyEvents.isEmpty())
      }
    }

  @Test
  fun `cancelling sync after a commit cannot leave the player at the old position`() =
    scope.runTest {
      withPausedBook { _, book ->
        val finish = CompletableDeferred<Unit>()
        afterPositionWrite(book) { finish.await() }
        val sync = async { remoteProgress.apply(book.remoteJump()) }
        runCurrent()
        assertEquals(80_000L, currentBook.position)
        sync.cancel()
        finish.complete(Unit)
        sync.join()
        assertTrue(sync.isCancelled)
        awaitReady()
        player.shouldHavePosition(1, 20_000)
        assertEquals(1F, internalPlayer.playbackParameters.speed)
        assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
      }
    }

  @Test
  fun `play on the controller during a commit keeps the visible position`() = scope.runTest {
    withPausedBook { app, book ->
      val finish = CompletableDeferred<Unit>()
      afterPositionWrite(book) { finish.await() }
      val sync = async { remoteProgress.apply(book.remoteJump()) }
      runCurrent()
      try {
        assertEquals(80_000L, currentBook.position)
        app.playSelected(bookId)
        runCurrent()
        assertTrue(player.playWhenReady)
      } finally {
        finish.complete(Unit)
      }
      assertTrue(sync.await())
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertTrue(player.playWhenReady)
      assertEquals(0, internalPlayer.currentMediaItemIndex)
      assertEquals(book.chapters.first().id, currentBook.content.currentChapter)
      assertTrue(historyEvents.none { it.source == ListeningEvent.Source.OtherDevice })
    }
  }

  @Test
  fun `a different book loaded after a commit keeps its position and speed`() = scope.runTest {
    withPausedBook { _, book ->
      afterPositionWrite(book) {
        setMediaItems(
          twoChaptersOfAMinute(),
          positionInChapter = 30_000,
          bookId = BookId("other"),
        )
        player.prepare()
      }
      assertTrue(remoteProgress.apply(book.remoteJump()))
      awaitReady()
      player.shouldHavePosition(0, 30_000)
      assertEquals(1F, internalPlayer.playbackParameters.speed)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `an impossible target never reaches storage`() = scope.runTest {
    withPausedBook { _, book ->
      val result = remoteProgress.apply(book.remoteJump(70_000))
      assertFalse(result)
      player.shouldHavePosition(0, 0)
      assertEquals(book, currentBook)
      assertTrue(historyEvents.isEmpty())
      coVerify(exactly = 0) { repository.updateBook(book.id, any()) }
    }
  }

  @Test
  fun `a rejected write leaves the paused position and speed untouched`() = scope.runTest {
    withPausedBook { _, book ->
      beforePositionWrite(book) {
        currentBook = currentBook.update { it.copy(lastPlayedAt = Clock.System.now()) }
      }
      assertFalse(remoteProgress.apply(book.remoteJump()))
      internalPlayer.shouldHavePosition(0, 0)
      assertTrue(historyEvents.isEmpty())
      shadowOf(Looper.getMainLooper()).idle()
      awaitReady()
      runCurrent()
      player.shouldHavePosition(0, 0)
      assertEquals(1F, player.playbackParameters.speed)
    }
  }

  @Test
  fun `a headset skip blocks a stale import and lets the next book sync`() = scope.runTest {
    withPausedBook { _, book ->
      seekTimeStore.updateData { 20.seconds }
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      player.seekToNext()
      assertEquals(20_000L, player.currentPosition)
      every { commandSourceResolver.current() } returns null
      assertEquals(
        LoadedProgressResult.Rejected,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      player.shouldHavePosition(0, 20_000)
      assertEquals(20_000L, currentBook.position)
      assertEquals(ListeningEvent.Source.Headset, historyEvents.single().source)

      setMediaItems(twoChaptersOfAMinute(), positionInChapter = 30_000, bookId = BookId("second"))
      player.prepare()
      awaitReady()
      player.shouldHavePosition(0, 30_000)
      assertEquals(
        LoadedProgressResult.Saved,
        loadedProgress.applyIfLoaded(currentBook.remoteJump()),
      )
      player.shouldHavePosition(1, 20_000)
      assertEquals(80_000L, currentBook.position)
      assertFalse(player.playWhenReady)
      assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.last().source)
    }
  }

  @Test
  fun `a failed batch still confirms the saved jump and an unchanged book`() = scope.runTest {
    withPausedBook { _, loaded ->
      val other = book(twoChaptersOfAMinute(), BookId("other"))
      val unchanged = book(twoChaptersOfAMinute(), BookId("unchanged"))
      coEvery { repository.get(other.id) } returns other
      coEvery { repository.get(unchanged.id) } returns unchanged
      coEvery { repository.updateBooks(setOf(other.id), any()) } answers
        {
          val changed = other.update(secondArg<(BookContent) -> BookContent>())
          assertEquals(80_000L, changed.position)
          throw android.database.sqlite.SQLiteFullException()
        }
      val same = unchanged.remoteJump().copy(progress = ReadingProgress.NotStarted)
      val results = remoteProgress.apply(listOf(loaded.remoteJump(), other.remoteJump(), same))
      assertEquals(setOf(loaded.id, unchanged.id), results)
      assertEquals(80_000L, currentBook.position)
      player.shouldHavePosition(1, 20_000)
      assertFalse(player.playWhenReady)
      assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
    }
  }

  @Test
  fun `a local seek during an import permits the next position import`() = scope.runTest {
    withPausedBook { _, book ->
      beforePositionWrite(book) { player.seekTo(0, 25_000) }
      assertFalse(remoteProgress.apply(book.remoteJump()))
      awaitReady()
      runCurrent()
      assertEquals(25_000L, currentBook.position)
      val fresh = currentBook.remoteJump(40_000).copy(playedAt = Clock.System.now() + 30.seconds)
      assertTrue(remoteProgress.apply(fresh))
      awaitReady()
      player.shouldHavePosition(1, 40_000)
      assertEquals(100_000L, currentBook.position)
    }
  }

  @Test
  fun `a local seek to the same time blocks an import during the save`() = scope.runTest {
    withPausedBook { _, book ->
      val locked = CompletableDeferred<Unit>()
      val finishLocalWrite = CompletableDeferred<Unit>()
      val saved = CompletableDeferred<Unit>()
      coEvery { repository.updateBook(book.id, any()) } coAnswers
        {
          val update = secondArg<(BookContent) -> BookContent>()
          if (locked.complete(Unit)) {
            val next = currentBook.update(update)
            finishLocalWrite.await()
            currentBook = next
            saved.complete(Unit)
          } else {
            finishLocalWrite.complete(Unit)
            saved.await()
            currentBook = currentBook.update(update)
          }
        }
      player.seekTo(0, 0)
      runCurrent()
      assertTrue(locked.isCompleted)
      val result = remoteProgress.apply(book.remoteJump())
      finishLocalWrite.complete(Unit)
      runCurrent()
      assertFalse(result)
      assertTrue(currentBook.content.lastPlayedAt > book.content.lastPlayedAt)
      updater.flushPositionNow()
      assertEquals(0L, currentBook.position)
      assertEquals(0 to 0L, player.currentMediaItemIndex to player.currentPosition)
    }
  }

  @Test
  fun `a local seek after the sync reads the player keeps its place`() = scope.runTest {
    withPausedBook { _, book ->
      listOf(0 to 25_000L, 1 to 0L).forEach { (chapter, time) ->
        player.seekTo(chapter, time)
        assertEquals(
          LoadedProgressResult.Rejected,
          loadedProgress.applyIfLoaded(book.remoteJump()),
        )
        awaitReady()
        player.shouldHavePosition(chapter, time)
        assertEquals(1F, player.playbackParameters.speed)
        assertTrue(historyEvents.isEmpty())
      }
    }
  }

  @Test
  fun `play from the app before the remote seek`() = scope.runTest {
    withPausedBook { app, book ->
      app.playSelected(bookId, ListeningEvent.Source.App)
      assertEquals(
        LoadedProgressResult.Rejected,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      TestPlayerRunHelper.advance(internalPlayer).untilPosition(0, 1_000)
      assertTrue(player.playWhenReady)
      assertEquals(1F, player.playbackParameters.speed)
      assertTrue(historyEvents.none { it.source == ListeningEvent.Source.OtherDevice })
    }
  }

  @Test
  fun `a sync during the idle period does not postpone controller release`() = scope.runTest {
    withPausedBook { app, book ->
      app.connection.withController {}
      app.pause()
      runCurrent()
      advanceTimeBy(4.seconds)
      assertTrue(sessionController.isConnected)
      assertEquals(LoadedProgressResult.Saved, loadedProgress.applyIfLoaded(book.remoteJump()))
      advanceTimeBy(1.seconds)
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      assertFalse(sessionController.isConnected)
    }
  }

  @Test
  fun `sync does not connect to a stopped service`() = scope.runTest {
    withPausedBook { app, book ->
      activePlayback.detach()
      assertEquals(
        LoadedProgressResult.NotLoaded,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      verify(exactly = 0) {
        val _ = app.connection
      }
    }
  }

  @Test
  fun `sync moves a paused book without connecting a controller`() = scope.runTest {
    withPausedBook { app, book ->
      every { app.connection } returns
        MediaControllerConnection(backgroundScope) { fail("Unexpected connection") }
      assertEquals(LoadedProgressResult.Saved, loadedProgress.applyIfLoaded(book.remoteJump()))
      player.shouldHavePosition(1, 20_000)
      assertFalse(player.playWhenReady)
    }
  }

  @Test
  fun `a book loaded during sync keeps its position and speed`() = scope.runTest {
    withPausedBook { _, book ->
      setMediaItems(
        book.chapters,
        positionInChapter = 5_000,
        playbackSpeed = 1.25F,
        bookId = BookId("another book"),
      )
      awaitReady()
      assertEquals(
        LoadedProgressResult.NotLoaded,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      player.shouldHavePosition(0, 5_000)
      assertEquals(1.25F, player.playbackParameters.speed)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `first folder sync after changing gain saves the latest local speed for Play`() =
    scope.runTest {
      currentBook = book(twoChaptersOfAMinute(), bookId)
      lastPlaybackSpeedStore.updateData { 1.25F }
      withAppController { app ->
        app.setGain(bookId, Decibel(2F))
        runCurrent()
        awaitReady()
        val jump = currentBook.remoteJump()
        lastPlaybackSpeedStore.updateData { 1.5F }
        assertTrue(remoteProgress.apply(jump))
        awaitReady()
        assertEquals(80_000L, currentBook.position)
        assertEquals(jump.playedAt, currentBook.content.lastPlayedAt)
        assertEquals(1.5F, currentBook.content.playbackSpeed)
        assertEquals(1.5F, player.playbackParameters.speed)

        lastPlaybackSpeedStore.updateData { 1.75F }
        app.playBook(bookId)
        runCurrent()
        assertTrue(player.playWhenReady)
        assertEquals(1.5F, player.playbackParameters.speed)
      }
    }

  @Test
  fun `changing speed in the app before sync keeps the new speed and takes the remote position`() =
    scope.runTest {
      withPausedBook { app, book ->
        app.setSpeed(bookId, 1.25F)
        assertEquals(
          LoadedProgressResult.Saved,
          loadedProgress.applyIfLoaded(book.remoteJump()),
        )
        shadowOf(Looper.getMainLooper()).idle()
        player.shouldHavePosition(1, 20_000)
        assertEquals(1.25F, player.playbackParameters.speed)
        assertEquals(1.25F, currentBook.content.playbackSpeed)
        assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
      }
    }

  @Test
  fun `changing speed on the player before sync keeps the new speed and takes the remote position`() =
    scope.runTest {
      withPausedBook { _, book ->
        player.setPlaybackSpeed(1.25F)
        assertTrue(remoteProgress.apply(book.remoteJump()))
        player.shouldHavePosition(1, 20_000)
        assertEquals(1.25F, player.playbackParameters.speed)
        assertEquals(1.25F, currentBook.content.playbackSpeed)
        assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
      }
    }

  @Test
  fun `the old chapter of a replaced book does not block a remote position`() = scope.runTest {
    withPausedBook { _, loaded ->
      val replacement = book(twoChaptersOfAMinute(), loaded.id)
      assertEquals(
        LoadedProgressResult.NotLoaded,
        loadedProgress.applyIfLoaded(replacement.remoteJump()),
      )
      player.shouldHavePosition(0, 0)
    }
  }

  @Test
  fun `a stale buffering controller cannot block a paused player`() = scope.runTest {
    withPausedBook { app, book ->
      val controller =
        spyk(sessionController) {
          every { playbackState } returns Player.STATE_BUFFERING
          every { playWhenReady } returns true
          every { isPlaying } returns false
        }
      every { app.connection } returns
        mockk {
          every { inUse } returns false
          every { connected } returns controller
        }

      assertEquals(
        LoadedProgressResult.Saved,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      player.shouldHavePosition(1, 20_000)
      assertEquals(1F, player.playbackParameters.speed)
      assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
    }
  }

  @Test
  fun `playback starts before a seek from another device`() = scope.runTest {
    withPausedBook { _, book ->
      player.play()
      assertEquals(
        LoadedProgressResult.Rejected,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      TestPlayerRunHelper.advance(internalPlayer).untilPosition(0, 1_000)
      assertTrue(player.playWhenReady)
      assertEquals(1F, player.playbackParameters.speed)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a finished book with new chapter marks takes the remote position and stays paused`() =
    scope.runTest {
      val chapters = twoChaptersOfAMinute()
      setMediaItems(chapters, currentChapter = chapters.last(), positionInChapter = 59_000)
      player.prepare()
      awaitReady()
      TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)
      shadowOf(Looper.getMainLooper()).idle()
      val changed =
        chapters.last().copy(markData = listOf(MarkData(0, "One"), MarkData(10_000, "Two")))
      val finished =
        currentBook.copy(chapters = listOf(chapters.first(), changed)).update {
          it.copy(positionInChapter = changed.duration)
        }

      withAppController { _ ->
        currentBook = finished
        assertEquals(
          LoadedProgressResult.Saved,
          loadedProgress.applyIfLoaded(finished.remoteJump()),
        )
        shadowOf(Looper.getMainLooper()).idle()
        awaitReady()
        internalPlayer.shouldHavePosition(1, 20_000)
        assertFalse(player.playWhenReady)
      }
    }

  @Test
  fun `a paused player takes the remote position and keeps the local book speed`() = scope.runTest {
    withPausedBook(playbackSpeed = 1.5F) { _, book ->
      assertEquals(
        LoadedProgressResult.Saved,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      currentBookStore.updateData { BookId("another book") }
      shadowOf(Looper.getMainLooper()).idle()
      awaitReady()

      player.shouldHavePosition(1, 20_000)
      assertFalse(player.playWhenReady)
      assertEquals(1.5F, player.playbackParameters.speed)
      assertEquals(1.5F, currentBook.content.playbackSpeed)
      assertEquals(1F, lastPlaybackSpeedStore.data.first())
      assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
    }
  }

  @Test
  fun `a remote jump keeps its timestamp through duplicate callbacks and the next sync`() =
    scope.runTest {
      withPausedBook { _, book ->
        val remote = book.remoteJump()
        assertTrue(remoteProgress.apply(remote))
        awaitReady()
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        updater.flushPositionNow()
        assertEquals(80_000L, currentBook.position)
        assertEquals(1F, currentBook.content.playbackSpeed)
        assertEquals(remote.playedAt, currentBook.content.lastPlayedAt)
        assertTrue(remoteProgress.apply(remote.copy(book = currentBook)))
        assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
        coVerify(exactly = 1) { repository.updateBook(book.id, any()) }

        player.seekTo(1, 20_000)
        runCurrent()
        assertTrue(currentBook.content.lastPlayedAt > remote.playedAt)
      }
    }

  @Test
  fun `sync at the same position keeps the local speed and the original timestamp`() =
    scope.runTest {
      withPausedBook { _, book ->
        val first = book.remoteJump()
        assertTrue(remoteProgress.apply(first))
        awaitReady()
        player.setPlaybackSpeed(1.25F)
        runCurrent()
        val next = first.copy(book = currentBook, playedAt = first.playedAt + 30.seconds)
        assertTrue(remoteProgress.apply(next))
        assertEquals(first.playedAt, currentBook.content.lastPlayedAt)
        assertEquals(1.25F, currentBook.content.playbackSpeed)
        assertEquals(1.25F, player.playbackParameters.speed)
        assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
      }
    }

  @Test
  fun `retrying a failed save keeps the speed set after the failure`() = scope.runTest {
    withPausedBook { _, book ->
      beforePositionWrite(book) { throw FileNotFoundException() }
      val remote = book.remoteJump()
      assertFalse(remoteProgress.apply(remote))
      assertEquals(book, currentBook)
      shadowOf(Looper.getMainLooper()).idle()
      player.shouldHavePosition(0, 0)
      assertTrue(historyEvents.isEmpty())

      player.setPlaybackSpeed(1.25F)
      runCurrent()
      assertEquals(1.25F, currentBook.content.playbackSpeed)

      assertTrue(remoteProgress.apply(remote))
      awaitReady()
      player.shouldHavePosition(1, 20_000)
      assertEquals(80_000L, currentBook.position)
      assertEquals(remote.playedAt, currentBook.content.lastPlayedAt)
      assertEquals(1.25F, currentBook.content.playbackSpeed)
      assertEquals(1.25F, player.playbackParameters.speed)
      assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
    }
  }

  @Test
  fun `a newer jump can replace a failed save without a local echo`() = scope.runTest {
    withPausedBook { _, book ->
      val remote = book.remoteJump()
      coEvery { repository.updateBook(book.id, any()) } throws FileNotFoundException()
      assertFalse(remoteProgress.apply(remote))
      shadowOf(Looper.getMainLooper()).idle()
      updater.flushPositionNow()
      coVerify(exactly = 1) { repository.updateBook(book.id, any()) }
      afterPositionWrite(book) { withContext(Dispatchers.Main) { updater.release() } }
      assertTrue(remoteProgress.apply(book.remoteJump(30_000)))
      assertEquals(90_000L, currentBook.position)
      runCurrent()
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `sync and file changes wait for a headset restart of a finished book`() = scope.runTest {
    withAppController {
      finishBook()
      runCurrent()
      val finished = currentBook
      assertEquals(BookCategory.FINISHED, finished.content.status)
      val read = CompletableDeferred<Book>()
      coEvery { repository.get(bookId) } coAnswers { read.await() } andThen finished
      playFromOutside(ListeningEvent.Source.Headset)
      try {
        assertPendingSeekBlocksChanges()
        assertEquals(finished, currentBook)
        assertTrue(historyEvents.isEmpty())
      } finally {
        read.complete(finished)
      }
      runCurrent()
      assertFalse(player.hasPendingSeek)
      assertTrue(player.playWhenReady)
      assertEquals(0, player.currentMediaItemIndex)
      assertEquals(0L, currentBook.position)
      assertEquals(ListeningEvent.Type.Play, historyEvents.single().type)
      assertEquals(ListeningEvent.Source.Headset, historyEvents.single().source)
    }
  }

  @Test
  fun `sync and file changes wait for the automatic rewind after pause`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    withAppController {
      autoRewindAmountStore.updateData { 5.seconds }
      withContext(Dispatchers.Main.immediate) {
        player.play()
        player.pause()
        assertPendingSeekBlocksChanges()
        assertEquals(15_000L, player.currentPosition)
      }
      runCurrent()
      assertFalse(player.hasPendingSeek)
      player.shouldHavePosition(0, 10_000)
      assertEquals(10_000L, currentBook.position)
      assertEquals(
        LoadedProgressResult.Saved,
        loadedProgress.applyIfLoaded(currentBook.remoteJump()),
      )
      player.shouldHavePosition(1, 20_000)
      assertFalse(player.playWhenReady)
      assertEquals(ListeningEvent.Source.OtherDevice, historyEvents.single().source)
    }
  }

  private suspend fun assertPendingSeekBlocksChanges() {
    assertTrue(player.hasPendingSeek)
    assertEquals(
      LoadedProgressResult.Rejected,
      loadedProgress.applyIfLoaded(currentBook.remoteJump()),
    )
    assertEquals(
      FileChangeResult.Deferred,
      coordinator.changeFiles(setOf(bookId)) { fail("Unexpected file change") },
    )
  }

  @Test
  fun `a report checkpoints the playing book before its scheduled save`() = scope.runTest {
    withPausedBook { app, book ->
      player.play()
      player.seekTo(0, 20_000)
      awaitReady()
      runCurrent()
      currentBook = book
      assertTrue(app.savePositionForSync(BookId("other")))
      assertEquals(0L, currentBook.position)
      assertTrue(app.savePositionForSync(book.id))
      assertTrue(currentBook.position >= 20_000L)
    }
  }

  @Test
  fun `sync retries a failed paused seek and keeps later settings`() = scope.runTest {
    withPausedBook { app, book ->
      beforePositionWrite(book) { throw android.database.sqlite.SQLiteFullException() }
      player.seekTo(0, 20_000)
      awaitSkip()
      val afterSeek = Clock.System.now()
      assertEquals(0L, currentBook.position)
      player.shouldHavePosition(0, 20_000)
      player.setPlaybackSpeed(1.25F)
      runCurrent()
      assertTrue(app.savePositionForSync(BookId("other")))
      assertEquals(0L, currentBook.position)

      assertTrue(app.savePositionForSync(book.id))
      assertEquals(20_000L, currentBook.position)
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      assertTrue(currentBook.content.lastPlayedAt <= afterSeek)
      assertEquals(1.25F, currentBook.content.playbackSpeed)
      val saved = currentBook
      assertTrue(app.savePositionForSync(book.id))
      assertEquals(saved, currentBook)
    }
  }

  @Test
  fun `retrying a jump to an earlier file reopens a finished book`() = scope.runTest {
    withPausedBook { app, book ->
      app.markBook(book.id, BookCategory.FINISHED)
      awaitReady()
      coEvery { repository.updateBook(book.id, any()) } throws FileNotFoundException()
      app.jumpToBookmark(book.id, 20_000, book.chapters.first().id)
      awaitSkip()
      assertEquals(BookCategory.FINISHED, currentBook.content.status)
      player.shouldHavePosition(0, 20_000)

      afterPositionWrite(book) {}
      assertTrue(app.savePositionForSync(book.id))
      assertEquals(BookCategory.CURRENT, currentBook.content.status)
      assertEquals(20_000L, currentBook.position)
    }
  }

  @Test
  fun `a failed retry keeps the original paused seek until storage recovers`() = scope.runTest {
    withPausedBook { app, book ->
      coEvery { repository.updateBook(book.id, any()) } throws FileNotFoundException()
      player.seekTo(0, 20_000)
      awaitSkip()
      assertFalse(app.savePositionForSync(book.id))
      assertEquals(0L, currentBook.position)

      afterPositionWrite(book) {}
      assertTrue(app.savePositionForSync(book.id))
      assertEquals(20_000L, currentBook.position)
    }
  }

  @Test
  fun `a reset replaces an unsaved paused seek`() = scope.runTest {
    withPausedBook { app, book ->
      beforePositionWrite(book) { throw FileNotFoundException() }
      player.seekTo(0, 20_000)
      awaitSkip()
      app.markBook(book.id, BookCategory.NOT_STARTED)
      awaitSkip()
      assertTrue(app.savePositionForSync(book.id))
      assertEquals(BookCategory.NOT_STARTED, currentBook.content.status)
      assertEquals(0L, currentBook.position)
    }
  }

  @Test
  fun `an older save cannot clear the retry for a newer paused seek`() = scope.runTest {
    withPausedBook { app, book ->
      val finish = CompletableDeferred<Unit>()
      afterPositionWrite(book) { finish.await() }
      player.seekTo(0, 20_000)
      runCurrent()
      assertEquals(20_000L, currentBook.position)
      beforePositionWrite(book) { throw FileNotFoundException() }
      player.seekTo(0, 35_000)
      runCurrent()
      finish.complete(Unit)
      awaitSkip()
      assertEquals(20_000L, currentBook.position)

      assertTrue(app.savePositionForSync(book.id))
      assertEquals(35_000L, currentBook.position)
    }
  }

  @Test
  fun `a newer jump replaces a failed paused seek before sync`() = scope.runTest {
    withPausedBook { app, book ->
      beforePositionWrite(book) { throw FileNotFoundException() }
      player.seekTo(0, 20_000)
      awaitSkip()
      assertEquals(0L, currentBook.position)
      player.seekTo(0, 35_000)
      awaitSkip()
      assertTrue(app.savePositionForSync(book.id))
      assertEquals(35_000L, currentBook.position)
    }
  }

  @Test
  fun `a pause report waits only for the save of its own book`() = scope.runTest {
    withPausedBook { app, book ->
      val finish = CompletableDeferred<Unit>()
      afterPositionWrite(book) { finish.await() }
      player.seekTo(0, 20_000)
      runCurrent()
      val report = async { app.savePositionForSync(book.id) }
      runCurrent()
      try {
        assertTrue(app.savePositionForSync(BookId("other")))
        assertFalse(report.isCompleted)
      } finally {
        finish.complete(Unit)
      }
      assertTrue(report.await())
      assertEquals(20_000, currentBook.position)
    }
  }

  @Test
  fun `a pending widget command blocks sync before the controller connects`() = scope.runTest {
    withPausedBook { app, book ->
      val pending = CompletableDeferred<MediaController>()
      every { app.connection } returns MediaControllerConnection(backgroundScope) { pending }
      app.playSelected(bookId, ListeningEvent.Source.Widget)
      runCurrent()
      assertEquals(
        LoadedProgressResult.Rejected,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      player.shouldHavePosition(0, 0)
      assertEquals(1F, player.playbackParameters.speed)
      assertTrue(historyEvents.isEmpty())
      pending.complete(sessionController)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      assertTrue(player.playWhenReady)
    }
  }

  @Test
  fun `a local skip starts at the original position while the write waits`() = scope.runTest {
    withPausedBook { _, book ->
      seekTimeStore.updateData { 20.seconds }
      beforePositionWrite(book) { player.seekForward() }
      val result = remoteProgress.apply(book.remoteJump())
      assertFalse(result)
      runCurrent()
      awaitReady()
      player.shouldHavePosition(0, 20_000)
      assertEquals(20_000L, currentBook.position)
      assertTrue(historyEvents.none { it.source == ListeningEvent.Source.OtherDevice })
      assertEquals(1F, player.playbackParameters.speed)
    }
  }

  @Test
  fun `a local speed change while saving keeps the jump and the new speed`() = scope.runTest {
    withPausedBook { _, book ->
      val committed = CompletableDeferred<Unit>()
      var first = true
      coEvery { repository.updateBook(book.id, any()) } coAnswers
        {
          val update = secondArg<(BookContent) -> BookContent>()
          if (first) {
            first = false
            player.setPlaybackSpeed(1.25F)
            currentBook = currentBook.update(update)
            committed.complete(Unit)
          } else {
            committed.await()
            currentBook = currentBook.update(update)
          }
        }
      assertEquals(LoadedProgressResult.Saved, loadedProgress.applyIfLoaded(book.remoteJump()))
      runCurrent()
      assertEquals(80_000L, currentBook.position)
      assertEquals(1.25F, currentBook.content.playbackSpeed)
      player.shouldHavePosition(1, 20_000)
      assertEquals(1.25F, player.playbackParameters.speed)
      assertEquals(1.25F, lastPlaybackSpeedStore.data.first())
    }
  }

  @Test
  fun `returning to the original speed during a write keeps it for that import`() = scope.runTest {
    withPausedBook { _, book ->
      afterPositionWrite(book) {
        player.setPlaybackSpeed(1.25F)
        player.setPlaybackSpeed(1F)
      }

      assertTrue(remoteProgress.apply(book.remoteJump()))
      runCurrent()
      assertEquals(80_000L, currentBook.position)
      assertEquals(1F, currentBook.content.playbackSpeed)
      assertEquals(1F, player.playbackParameters.speed)
    }
  }

  @Test
  fun `replacing the target file while paused leaves the old playlist alone`() = scope.runTest {
    withPausedBook { _, loaded ->
      val replacement =
        book(listOf(loaded.chapters.first(), twoChaptersOfAMinute().last()), loaded.id)
      assertEquals(
        LoadedProgressResult.Rejected,
        loadedProgress.applyIfLoaded(replacement.remoteJump()),
      )
      player.shouldHavePosition(0, 0)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a short sync jump forward across a chapter mark offers a return`() =
    checkSyncJump(25_000, 45_000, ListeningEvent.Type.ChapterChange, undoable = true)

  @Test
  fun `a short sync jump back across a chapter mark offers a return`() =
    checkSyncJump(45_000, 25_000, ListeningEvent.Type.ChapterChange, undoable = true)

  @Test
  fun `a short sync jump within a chapter offers no return`() =
    checkSyncJump(5_000, 25_000, ListeningEvent.Type.Seek, undoable = false)

  @Test
  fun `a 30 second sync jump across a chapter mark remains an undoable seek`() =
    checkSyncJump(15_000, 45_000, ListeningEvent.Type.Seek, undoable = true)

  private fun checkSyncJump(
    from: Long,
    to: Long,
    type: ListeningEvent.Type,
    undoable: Boolean,
  ) = scope.runTest {
    val markDuration = 40_000L
    val chapter =
      chapter(
        ChapterMark(startMs = 0, endMs = markDuration - 1, name = null),
        ChapterMark(startMs = markDuration, endMs = 2 * markDuration - 1, name = null),
      )
    setMediaItems(listOf(chapter), positionInChapter = from)
    player.prepare()
    awaitReady()
    withAppController {
      val result = loadedProgress.applyIfLoaded(currentBook.remoteJump(to))
      awaitSkip()
      assertEquals(LoadedProgressResult.Saved, result)
      player.shouldHavePosition((to / markDuration).toInt(), to % markDuration)
      assertFalse(player.playWhenReady)
      val event = historyEvents.single()
      assertEquals(ListeningEvent.Source.OtherDevice, event.source)
      assertEquals(from, event.time)
      assertEquals(to, event.toTime)
      assertEquals(if (undoable) from else null, historyRecorder.lastJump.value?.from?.time)
      assertEquals(type, event.type)
    }
  }

  @Test
  fun `a remote jump to the end keeps the file duration and time at the last mark`() =
    scope.runTest {
      withPausedBook { _, book ->
        val remote = book.remoteJump(60_000)
        assertEquals(LoadedProgressResult.Saved, loadedProgress.applyIfLoaded(remote))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        updater.flushPositionNow()
        player.shouldHavePosition(1, 59_999)
        assertEquals(60_000L, currentBook.content.positionInChapter)
        assertEquals(remote.playedAt, currentBook.content.lastPlayedAt)
      }
    }

  @Test
  fun `a new service waits until a loaded import commits`() = scope.runTest {
    withPausedBook { _, book ->
      lateinit var next: Deferred<Long>
      coEvery { repository.updateBook(book.id, any()) } coAnswers
        {
          val updated = currentBook.update(secondArg<(BookContent) -> BookContent>())
          activePlayback.detach()
          updater.saveAndRelease()
          next =
            async(start = CoroutineStart.UNDISPATCHED) {
              coordinator.loadBook(book.id) { currentBook.position }
            }
          assertFalse(next.isCompleted)
          currentBook = updated
        }
      assertTrue(remoteProgress.apply(book.remoteJump()))
      assertEquals(80_000L, next.await())
      runCurrent()
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a seek and speed change during insertion keep the local speed`() = scope.runTest {
    withPausedBook { _, book ->
      afterPositionWrite(book) {
        player.seekTo(0, 25_000)
        player.setPlaybackSpeed(1.25F)
      }
      assertTrue(remoteProgress.apply(book.remoteJump()))
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      assertEquals(25_000L, currentBook.position)
      assertEquals(1.25F, currentBook.content.playbackSpeed)
      assertEquals(1.25F, internalPlayer.playbackParameters.speed)
      assertEquals(1.25F, player.playbackParameters.speed)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a new load waits for the last speed change when the service stops`() = scope.runTest {
    withPausedBook { _, book ->
      val gate = CompletableDeferred<Unit>()
      coEvery { repository.updateBook(book.id, any()) } coAnswers
        {
          gate.await()
          currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
        }
      player.setPlaybackSpeed(1.25F)
      runCurrent()
      val next =
        async(start = CoroutineStart.UNDISPATCHED) {
          coordinator.loadBook(book.id) { currentBook.content.playbackSpeed }
        }
      val waiting = !next.isCompleted
      gate.complete(Unit)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertTrue(waiting)
      assertEquals(1.25F, next.await())
    }
  }

  @Test
  fun `closing the player during a remote jump does not confirm the write`() = scope.runTest {
    withPausedBook { _, book ->
      coEvery { repository.updateBook(book.id, any()) } coAnswers
        {
          withContext(Dispatchers.Main) { updater.release() }
          currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
        }

      val result = remoteProgress.apply(book.remoteJump())

      assertFalse(result)
      assertEquals(book, currentBook)
    }
  }

  @Test
  fun `a local jump while saving a remote jump wins even after the player reports again`() =
    scope.runTest {
      withPausedBook { _, book ->
        beforePositionWrite(book) { player.seekTo(0, 25_000) }
        val remote = book.remoteJump()
        assertFalse(remoteProgress.apply(remote))
        awaitReady()
        runCurrent()
        assertEquals(25_000L, currentBook.position)
        assertTrue(currentBook.content.lastPlayedAt > remote.playedAt)
        assertTrue(historyEvents.none { it.source == ListeningEvent.Source.OtherDevice })
      }
    }

  @Test fun `play B while saving A keeps the imported position of A`() = playOtherBook(true)

  @Test fun `play B after saving A keeps the imported position of A`() = playOtherBook(false)

  private fun playOtherBook(duringSave: Boolean) = scope.runTest {
    withPausedBook { app, loaded ->
      val other = book(loaded.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      coEvery { repository.updateBook(other.id, any()) } just Runs
      val finish = CompletableDeferred<Unit>()
      afterPositionWrite(loaded) { finish.await() }
      val remote = loaded.remoteJump().copy(playedAt = Clock.System.now() - 10.seconds)
      val sync = async { remoteProgress.apply(remote) }
      runCurrent()
      try {
        assertEquals(80_000L, currentBook.position)
        if (duringSave) {
          app.playBook(other.id)
          runCurrent()
          assertTrue(app.connection.inUse)
        }
      } finally {
        finish.complete(Unit)
      }
      assertTrue(sync.await())
      if (!duringSave) app.playBook(other.id)
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      coVerify {
        val _ = repository.get(other.id)
      }
      assertEquals(loaded.id, currentBook.id)
      assertEquals(
        80_000L to remote.playedAt,
        currentBook.position to currentBook.content.lastPlayedAt,
      )
    }
  }

  @Test
  fun `changing volume while connecting keeps the remote position`() = volumeDuringImport(true)

  @Test fun `changing volume when connected keeps the remote position`() = volumeDuringImport(false)

  private fun volumeDuringImport(connecting: Boolean) = scope.runTest {
    withPausedBook { app, book ->
      val pending = CompletableDeferred<MediaController>()
      if (!connecting) pending.complete(sessionController)
      every { app.connection } returns MediaControllerConnection(backgroundScope) { pending }
      val finish = CompletableDeferred<Unit>()
      afterPositionWrite(book) { finish.await() }
      val remote = book.remoteJump().copy(playedAt = Clock.System.now() - 10.seconds)
      val sync = async { remoteProgress.apply(remote) }
      runCurrent()
      try {
        assertEquals(80_000L, currentBook.position)
        app.setVolume(0.5F)
        runCurrent()
        assertFalse(app.connection.inUse)
        assertEquals(0.5F, player.volume)
      } finally {
        finish.complete(Unit)
      }
      assertTrue(sync.await())
      if (connecting) pending.complete(sessionController)
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertEquals(80_000L, currentBook.position)
      player.shouldHavePosition(1, 20_000)
    }
  }

  @Test
  fun `play A while connecting protects the visible position of A`() = scope.runTest {
    withPausedBook { app, book ->
      val pending = CompletableDeferred<MediaController>()
      every { app.connection } returns MediaControllerConnection(backgroundScope) { pending }
      val finish = CompletableDeferred<Unit>()
      afterPositionWrite(book) { finish.await() }
      val sync = async { remoteProgress.apply(book.remoteJump()) }
      runCurrent()
      try {
        assertEquals(80_000L, currentBook.position)
        app.playSelected(bookId)
        runCurrent()
        assertTrue(app.connection.inUse)
      } finally {
        finish.complete(Unit)
      }
      assertTrue(sync.await())
      pending.complete(sessionController)
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      assertTrue(player.playWhenReady)
      assertEquals(book.chapters.first().id, currentBook.content.currentChapter)
      assertEquals(0, internalPlayer.currentMediaItemIndex)
      assertTrue(historyEvents.none { it.source == ListeningEvent.Source.OtherDevice })
    }
  }

  @Test
  fun `a pending speed command keeps the position import and the requested speed`() =
    pendingSpeed(true)

  @Test
  fun `a cancelled speed command cannot leave the player and saved speed apart`() =
    pendingSpeed(false)

  private fun pendingSpeed(connected: Boolean) = scope.runTest {
    withPausedBook { app, book ->
      val pending = CompletableDeferred<MediaController>()
      every { app.connection } returns MediaControllerConnection(backgroundScope) { pending }
      val finish = CompletableDeferred<Unit>()
      afterPositionWrite(book) { finish.await() }
      val sync = async { remoteProgress.apply(book.remoteJump()) }
      runCurrent()
      try {
        app.setSpeed(bookId, 1.25F)
        runCurrent()
        assertTrue(app.connection.inUse)
      } finally {
        finish.complete(Unit)
      }
      assertTrue(sync.await())
      val speedWhileConnecting = internalPlayer.playbackParameters.speed
      if (connected) pending.complete(sessionController) else pending.cancel()
      runCurrent()
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      awaitReady()
      player.shouldHavePosition(1, 20_000)
      val expected = if (connected) 1.25F else 1F
      assertEquals(expected, currentBook.content.playbackSpeed)
      assertEquals(expected, internalPlayer.playbackParameters.speed)
      assertEquals(1F, speedWhileConnecting)
    }
  }

  @Test
  fun `after a cold speed change a newer place still arrives and a local seek still counts`() =
    scope.runTest {
      val saved = book(twoChaptersOfAMinute(), bookId)
      currentBook = saved
      withAppController { app ->
        app.setSpeed(bookId, 1.25F)
        runControllerCommands()
        awaitReady()
        val remote = saved.remoteJump()
        assertTrue(remoteProgress.apply(remote))
        awaitReady()
        player.shouldHavePosition(1, 20_000)
        assertEquals(1.25F, player.playbackParameters.speed)
        player.seekTo(1, 25_000)
        runCurrent()
        assertEquals(85_000L, currentBook.position)
        assertTrue(currentBook.content.lastPlayedAt > remote.playedAt)
      }
    }

  @Test
  fun `switching books while saving a new position keeps the import for a finished book`() =
    scope.runTest {
      finishBook()
      currentBook = currentBook.update { it.copy(positionInChapter = 60_000) }
      withAppController { app ->
        val book = currentBook
        assertTrue(player.playWhenReady)
        val finish = CompletableDeferred<Unit>()
        afterPositionWrite(book) { finish.await() }
        val sync = async { remoteProgress.apply(book.remoteJump()) }
        runCurrent()
        try {
          assertEquals(80_000L, currentBook.position)
          val other = book(book.chapters, BookId("other"))
          coEvery { repository.get(other.id) } returns other
          app.openBook(other.id)
          runCurrent()
          shadowOf(Looper.getMainLooper()).idle()
          runCurrent()
        } finally {
          finish.complete(Unit)
        }
        assertTrue(sync.await())
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(80_000L, currentBook.position)
      }
    }

  @Test
  fun `a pending gain write does not block a position import`() = scope.runTest {
    withPausedBook { _, book ->
      val finish = CompletableDeferred<Unit>()
      afterPositionWrite(book) { finish.await() }
      player.setGain(Decibel(2F))
      runCurrent()
      val sync = async { remoteProgress.apply(book.remoteJump()) }
      runCurrent()
      finish.complete(Unit)
      assertTrue(sync.await())
      assertEquals(2F, currentBook.content.gain)
      assertEquals(80_000L, currentBook.position)
      assertEquals(1F, currentBook.content.playbackSpeed)
    }
  }
}
