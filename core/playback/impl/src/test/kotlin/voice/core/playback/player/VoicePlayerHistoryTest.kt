package voice.core.playback.player

import android.content.Context
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.verify
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.robolectric.Shadows.shadowOf
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ChapterMark
import voice.core.data.ListeningEvent
import voice.core.data.ListeningTally
import voice.core.data.audioSeriesId
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.session.currentBookId
import voice.core.playback.session.search.book
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerState

internal class VoicePlayerHistoryTest : VoicePlayerFixture() {

  @Test
  fun `playing marks the book that plays as played, not the current one`() = scope.runTest {
    setMediaItems(listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))))
    currentBookStore.updateData { BookId("a book that was only opened") }

    player.play()
    runCurrent()

    assertNotEquals(
      illegal = Instant.fromEpochMilliseconds(0),
      actual = currentBook.content.lastPlayedAt,
    )
  }

  @Test
  fun `playing remembers the speed for new books`() = scope.runTest {
    setMediaItems(
      listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))),
      playbackSpeed = 1.75F,
      lastPlayedAt = Instant.fromEpochSeconds(1),
    )

    player.play()
    runCurrent()

    assertEquals(expected = 1.75F, actual = lastPlaybackSpeedStore.data.first())
  }

  @Test
  fun `changing the speed remembers it for new books`() = scope.runTest {
    setMediaItems(listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))))

    player.setPlaybackSpeed(1.25F)
    runCurrent()

    assertEquals(expected = 1.25F, actual = lastPlaybackSpeedStore.data.first())
  }

  @Test
  fun `loading a book does not change the speed for new books`() = scope.runTest {
    setMediaItems(
      listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))),
      playbackSpeed = 1.75F,
      lastPlayedAt = Instant.fromEpochSeconds(1),
    )

    assertEquals(expected = 1F, actual = lastPlaybackSpeedStore.data.first())
  }

  @Test
  fun `playing tells whether volume boost is on`() = scope.runTest {
    setMediaItems(listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null))), gain = 3F)

    player.play()
    player.pause()
    player.setGain(Decibel.Zero)
    player.play()

    assertEquals(expected = listOf("on", "off"), actual = plays.map { it["volume_boost"] })
  }

  @Test
  fun `player, skip silence on, 1_3x, press play, play with volume boost, skip silence on, faster up to 1_5x, from the app, from a folder`() =
    scope.runTest {
      setMediaItems(oneChapter(), playbackSpeed = 1.3F, skipSilence = true)

      playFromTheApp(ListeningEvent.Source.App)

      assertEquals(
        expected =
          listOf(
            mapOf(
              "volume_boost" to "off",
              "skip_silence" to "on",
              "speed" to "up_to_1_5x",
              "source" to "app",
              "book_from" to "folder",
            ),
          ),
        actual = plays,
      )
    }

  @Test
  fun `player, 1x, skip silence off, press play, play with skip silence off, 1x`() = scope.runTest {
    setMediaItems(oneChapter(), playbackSpeed = 1F, skipSilence = false)

    playFromTheApp(ListeningEvent.Source.App)

    assertEquals(expected = "off", actual = plays.single()["skip_silence"])
    assertEquals(expected = "1x", actual = plays.single()["speed"])
  }

  @Test
  fun `the speed ranges are slower than 1x, 1x, faster up to 1_5x and faster than 1_5x`() =
    scope.runTest {
      setMediaItems(oneChapter())

      listOf(0.95F, 1F, 1.05F, 1.5F, 1.55F).forEach { speed ->
        player.setPlaybackSpeed(speed)
        player.play()
        player.pause()
      }

      assertEquals(
        expected = listOf("slower", "1x", "up_to_1_5x", "up_to_1_5x", "faster"),
        actual = plays.map { it["speed"] },
      )
    }

  @Test
  fun `phone locked, play in the notification, play from the notification`() = scope.runTest {
    setMediaItems(oneChapter())

    playFromOutside(ListeningEvent.Source.Notification)

    assertEquals(expected = "notification", actual = plays.single()["source"])
  }

  @Test
  fun `headphones on, press the headphone button, play from the headset`() = scope.runTest {
    setMediaItems(oneChapter())

    playFromOutside(ListeningEvent.Source.Headset)

    assertEquals(expected = "headset", actual = plays.single()["source"])
  }

  @Test
  fun `android auto, press play in the car, play from the car`() = scope.runTest {
    setMediaItems(oneChapter())

    playFromOutside(ListeningEvent.Source.Car)

    assertEquals(expected = "car", actual = plays.single()["source"])
  }

  @Test
  fun `play from bluetooth, a watch, another app or an unknown controller`() = scope.runTest {
    setMediaItems(oneChapter())

    listOf(
        ListeningEvent.Source.Bluetooth,
        ListeningEvent.Source.Watch,
        ListeningEvent.Source.OtherApp,
        ListeningEvent.Source.Unknown,
      )
      .forEach {
        playFromOutside(it)
        player.pause()
      }

    assertEquals(
      expected = listOf("bluetooth", "watch", "other_app", "other_app"),
      actual = plays.map { it["source"] },
    )
  }

  @Test
  fun `the end of the book, press play, play counts again`() = scope.runTest {
    setMediaItems(oneChapter())
    player.seekTo(0, 19_000)
    player.prepare()
    awaitReady()
    playFromTheApp(ListeningEvent.Source.App)
    TestPlayerRunHelper.advance(internalPlayer).untilState(Player.STATE_ENDED)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(expected = Player.STATE_ENDED, actual = player.playbackState)
    assertTrue(player.playWhenReady)

    Util.handlePlayButtonAction(player)

    assertEquals(expected = 2, actual = plays.size)
  }

  @Test
  fun `a history jump names the book and keeps it playing`() = scope.runTest {
    withPausedBook { app, book ->
      player.play()
      shadowOf(Looper.getMainLooper()).idle()
      app.jumpFromHistory(book.id, 20_000, book.chapters.last().id)
      awaitSkip()
      assertEquals(1, player.currentMediaItemIndex)
      assertTrue(player.currentPosition >= 20_000)
      assertTrue(player.playWhenReady)
      assertEquals(1, historyEvents.count { it.toTime == 20_000L })
    }
  }

  @Test
  fun `a bookmark selects the target and pauses the other book`() = scope.runTest {
    withPausedBook { app, first ->
      player.play()
      shadowOf(Looper.getMainLooper()).idle()
      val other = book(first.chapters, BookId("other"))
      coEvery { repository.get(other.id) } returns other
      coEvery { repository.updateBook(other.id, any()) } just Runs
      app.jumpToBookmark(other.id, 20_000, other.chapters.last().id)
      awaitSkip()
      assertEquals(other.id, currentBookStore.data.first())
      assertEquals(
        PlaybackPosition(other.id, other.chapters.last().id, 20_000),
        player.playbackPosition(),
      )
      assertFalse(player.playWhenReady)
      assertEquals(listOf(first.id, other.id), historyEvents.map { it.bookId })
      assertEquals(ListeningEvent.Type.BookmarkJump, historyEvents.last().type)
    }
  }

  @Test
  fun `a history jump within the paused book stays paused`() = scope.runTest {
    withPausedBook { app, book ->
      app.jumpFromHistory(book.id, 20_000, book.chapters.last().id)
      awaitSkip()
      player.shouldHavePosition(1, 20_000)
      assertFalse(player.playWhenReady)
      assertEquals(20_000L, historyEvents.single().toTime)
    }
  }

  @Test
  fun `a bookmark past the feed duration resumes at the saved position`() =
    jumpPastFeedDuration(ListeningEvent.Type.BookmarkJump)

  @Test
  fun `a history jump past the feed duration resumes at the saved position`() =
    jumpPastFeedDuration(ListeningEvent.Type.Seek)

  private fun jumpPastFeedDuration(type: ListeningEvent.Type) = scope.runTest {
    val first = prepareSeries(targetIndex = 0, fileDuration = 700_000, delayLoad = true)
    val id = currentBook.id
    val second = currentBook.currentChapter.id
    withAppController { app ->
      if (type == ListeningEvent.Type.BookmarkJump) app.jumpToBookmark(id, 650_000, first)
      else app.jumpFromHistory(id, 650_000, first)
      runControllerCommands()
      internalPlayer.shouldHavePosition(0, 650_000)
      heldSource.setAllowPreparation(true)
      awaitPreparedSkip()
      assertFalse(player.playWhenReady)
      assertEquals(700_000, internalPlayer.duration)
      internalPlayer.shouldHavePosition(0, 650_000)
      player.shouldHavePosition(0, 650_000)
      val jump = historyEvents.single()
      assertEquals(type, jump.type)
      assertEquals(second, jump.chapterId)
      assertEquals(90_000, jump.time)
      assertEquals(first, jump.toChapterId)
      assertEquals(650_000, jump.toTime)
      app.playBook(id)
      runControllerCommands()
      TestPlayerRunHelper.advance(internalPlayer).untilPositionAtLeast(0, 651_000)
      assertEquals(0, internalPlayer.currentMediaItemIndex)
    }
  }

  @Test
  fun `a history jump stops at the measured end of a shorter episode`() = scope.runTest {
    val first = prepareSeries(targetIndex = 0, fileDuration = 550_000, delayLoad = false)
    withAppController { app ->
      app.jumpFromHistory(currentBook.id, 650_000, first)
      awaitPreparedSkip()
      player.shouldHavePosition(0, 549_999)
      assertEquals(549_999, historyEvents.single().toTime)
    }
  }

  @Test
  fun `a shorter last episode saves its real end and clears the chapter timer when it loads`() =
    scope.runTest {
      val last = prepareSeries(targetIndex = 1, fileDuration = 550_000, delayLoad = true)
      sleepTimer.enable(SleepTimerMode.EndOfChapter)
      withAppController { app ->
        app.jumpToBookmark(currentBook.id, 650_000, last)
        runControllerCommands()
        heldSource.setAllowPreparation(true)
        awaitPreparedSkip()
        player.shouldHavePosition(1, 549_999)
        assertEquals(549_999, currentBook.positionInChapter)
        assertEquals(SleepTimerState.Disabled, sleepTimer.state.value)
      }
    }

  @Test
  fun `play after a bookmark past the feed duration starts there while the last episode loads`() =
    scope.runTest {
      val last = prepareSeries(targetIndex = 1, fileDuration = 700_000, delayLoad = true)
      withAppController { app ->
        app.jumpToBookmark(currentBook.id, 650_000, last)
        app.playSelected(currentBook.id)
        runControllerCommands()
        assertTrue(player.playWhenReady)
        internalPlayer.shouldHavePosition(1, 650_000)
        heldSource.setAllowPreparation(true)
        awaitPreparedSkip()
        TestPlayerRunHelper.advance(internalPlayer).untilPositionAtLeast(1, 651_000)
        assertEquals(650_000L, historyEvents.first().toTime)
      }
    }

  private suspend fun TestScope.prepareSeries(
    targetIndex: Int,
    fileDuration: Long,
    delayLoad: Boolean,
  ): ChapterId {
    val id = audioSeriesId("story")
    val episodes =
      twoChaptersOfAMinute().map { it.copy(duration = 600_000, markData = emptyList()) }
    val target = episodes[targetIndex].id
    if (delayLoad) heldFile = target
    fileDurations[target] = fileDuration
    currentBookStore.updateData { id }
    coEvery { repository.get(id) } answers { currentBook }
    setMediaItems(
      episodes,
      currentChapter = episodes.single { it.id != target },
      positionInChapter = 90_000,
      bookId = id,
    )
    player.prepare()
    awaitReady()
    return target
  }

  @Test
  fun `a history jump beyond a shorter file records its new end`() = scope.runTest {
    withPausedBook { app, book ->
      app.jumpFromHistory(book.id, 80_000, book.chapters.last().id)
      awaitSkip()
      player.shouldHavePosition(1, 59_999)
      assertEquals(player.currentPosition, historyEvents.single().toTime)
    }
  }

  @Test
  fun `a delayed history jump cannot replace a later selection`() = scope.runTest {
    withPausedBook { app, first ->
      player.play()
      val target = book(first.chapters, BookId("target"))
      coEvery { repository.get(target.id) } returns target
      val connect = delayConnection(app)
      app.jumpFromHistory(target.id, 20_000, target.chapters.last().id)
      runCurrent()
      val other = BookId("other")
      currentBookStore.updateData { other }
      connect.complete(sessionController)
      runControllerCommands()
      assertEquals(other, currentBookStore.data.first())
      assertEquals(first.id, player.currentBookId())
      assertTrue(player.playWhenReady)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a bookmark removed while connecting leaves the playing book alone`() = scope.runTest {
    withPausedBook { app, first ->
      player.play()
      val target = book(first.chapters, BookId("target"))
      coEvery { repository.get(target.id) } returns target
      val connect = delayConnection(app)
      app.jumpToBookmark(target.id, 20_000, target.chapters.last().id)
      runCurrent()
      coEvery { repository.get(target.id) } returns null
      connect.complete(sessionController)
      runControllerCommands()
      assertEquals(first.id, currentBookStore.data.first())
      assertTrue(player.playWhenReady)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `play on the target keeps the bookmark jump that is connecting`() = scope.runTest {
    withPausedBook { app, first ->
      val target = book(first.chapters, BookId("target"))
      coEvery { repository.get(target.id) } returns target
      coEvery { repository.updateBook(target.id, any()) } just Runs
      val connect = delayConnection(app)
      app.jumpToBookmark(target.id, 20_000, target.chapters.last().id)
      runCurrent()
      currentBookStore.updateData { target.id }
      app.playSelected(target.id)
      runCurrent()
      connect.complete(sessionController)
      runControllerCommands()
      awaitSkip()
      assertEquals(target.id, player.currentBookId())
      assertEquals(1, player.currentMediaItemIndex)
      assertTrue(player.currentPosition >= 20_000)
      assertTrue(player.playWhenReady)
      assertEquals(1, historyEvents.count { it.type == ListeningEvent.Type.BookmarkJump })
    }
  }

  @Test
  fun `starting the sleep timer after a paused switch uses the selected book's saved position`() =
    scope.runTest {
      withPausedBook { app, loaded ->
        player.seekTo(1, 20_000)
        val chapters = twoChaptersOfAMinute()
        val selected =
          book(chapters, positionInChapter = 40_000).update {
            it.copy(currentChapter = chapters.last().id)
          }
        coEvery { repository.get(selected.id) } returns selected
        currentBookStore.updateData { selected.id }

        app.record(ListeningEvent.Type.SleepTimerStarted, ListeningEvent.Source.App)
        app.record(ListeningEvent.Type.SleepTimerStarted, ListeningEvent.Source.SleepTimer)
        runCurrent()

        assertEquals(
          listOf(
            PlaybackPosition(selected.id, chapters.last().id, 40_000),
            PlaybackPosition(loaded.id, loaded.chapters.last().id, 20_000),
          ),
          historyEvents.map { PlaybackPosition(it.bookId, it.chapterId, it.time) },
        )
        verify(exactly = 0) {
          val _ = app.connection
        }
      }
    }

  @Test
  fun `the timed sleep timer records once after both rewinds into the previous chapter`() =
    scope.runTest {
      withPausedBook { app, book ->
        player.seekTo(1, 4_000)
        awaitReady()
        player.play()

        app.pauseForSleepTimer(10.seconds)
        runControllerCommands()

        assertFalse(player.playWhenReady)
        player.shouldHavePosition(0, 51_999)
        val event = historyEvents.single()
        assertEquals(ListeningEvent.Type.SleepTimerEnded, event.type)
        assertEquals(ListeningEvent.Source.SleepTimer, event.source)
        assertEquals(book.id, event.bookId)
        assertEquals(book.chapters.first().id, event.chapterId)
        assertEquals(player.currentPosition, event.time)
      }
    }

  @Test
  fun `sleep timer history uses live or saved progress without a controller`() = scope.runTest {
    withPausedBook { app, book ->
      player.seekTo(0, 25_000)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      currentBook = book
      app.record(ListeningEvent.Type.SleepTimerStarted, ListeningEvent.Source.App)
      runCurrent()
      activePlayback.detach()
      app.pauseForSleepTimer(10.seconds)
      runCurrent()
      assertEquals(listOf(25_000L, 0L), historyEvents.map { it.time })
      verify(exactly = 0) {
        val _ = app.connection
      }
    }
  }

  @Test
  fun `the book ended, a seek plays on, tap a bookmark while it plays, no second play`() =
    scope.runTest {
      setMediaItems(oneChapter())
      player.seekTo(0, 19_000)
      player.prepare()
      awaitReady()
      playFromTheApp(ListeningEvent.Source.App)
      TestPlayerRunHelper.advance(internalPlayer).untilState(Player.STATE_ENDED)
      shadowOf(Looper.getMainLooper()).idle()

      player.seekTo(0, 5_000)
      awaitReady()
      shadowOf(Looper.getMainLooper()).idle()
      assertTrue(player.isPlaying)
      player.seekTo(0, 10_000)
      player.play()

      assertEquals(expected = 1, actual = plays.size)
    }

  @Test
  fun `android auto, pick another book while one plays, play from the car`() = scope.runTest {
    setMediaItems(oneChapter())
    player.prepare()
    awaitReady()
    playFromTheApp(ListeningEvent.Source.App)
    TestPlayerRunHelper.advance(internalPlayer).untilPendingCommandsAreFullyHandled()

    setMediaItems(oneChapter(), bookId = BookId("another book"))
    player.prepare()
    playFromOutside(ListeningEvent.Source.Car)

    assertEquals(expected = listOf("app", "car"), actual = plays.map { it["source"] })
  }

  @Test
  fun `android auto, a book plays, pick the same book again, no second play`() = scope.runTest {
    setMediaItems(oneChapter())
    player.prepare()
    awaitReady()
    playFromTheApp(ListeningEvent.Source.App)
    TestPlayerRunHelper.advance(internalPlayer).untilPendingCommandsAreFullyHandled()

    val items = mediaItemProvider.mediaItemsWithStartPosition(currentBook)
    player.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
    player.prepare()
    playFromOutside(ListeningEvent.Source.Car)

    assertEquals(expected = 1, actual = plays.size)
  }

  @Test
  fun `after a playback error, press play to retry, play counts again`() = scope.runTest {
    setMediaItems(oneChapter())
    player.prepare()
    awaitReady()
    playFromTheApp(ListeningEvent.Source.App)
    player.stop()
    assertEquals(expected = Player.STATE_IDLE, actual = player.playbackState)
    assertTrue(player.playWhenReady)

    Util.handlePlayButtonAction(player)

    assertEquals(expected = 2, actual = plays.size)
  }

  @Test
  fun `no book loaded, play from a headset, no play`() = scope.runTest {
    playFromOutside(ListeningEvent.Source.Headset)

    assertEquals(expected = emptyList(), actual = plays)
  }

  @Test
  fun `home screen, play on the widget, play from the widget`() = scope.runTest {
    setMediaItems(oneChapter())

    playFromTheApp(ListeningEvent.Source.Widget)

    assertEquals(expected = "widget", actual = plays.single()["source"])
  }

  @Test
  fun `shaking the phone after the sleep timer stopped, the timer starts again, play from the sleep timer`() =
    scope.runTest {
      setMediaItems(oneChapter())

      historyRecorder.record(
        type = ListeningEvent.Type.SleepTimerExtended,
        source = ListeningEvent.Source.SleepTimer,
        position = startOfTheBook(),
      )
      withAppController { app ->
        app.resumeLoadedBook()
        runCurrent()
      }
      assertEquals(ListeningEvent.Type.SleepTimerExtended, historyEvents.single().type)
      assertEquals(expected = "sleep_timer", actual = plays.single()["source"])
    }

  @Test
  fun `after a call, voice carries on by itself, nothing`() = scope.runTest {
    setMediaItems(oneChapter())
    internalPlayer.setAudioAttributes(
      AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
        .build(),
      true,
    )
    player.prepare()
    awaitReady()
    playFromTheApp(ListeningEvent.Source.App)
    TestPlayerRunHelper.advance(internalPlayer).untilPendingCommandsAreFullyHandled()
    val audioManager =
      ApplicationProvider.getApplicationContext<Context>()
        .getSystemService(AudioManager::class.java)
    val focusListener = shadowOf(audioManager).lastAudioFocusRequest.listener

    focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    TestPlayerRunHelper.advance(internalPlayer).untilPendingCommandsAreFullyHandled()
    assertEquals(
      expected = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS,
      actual = player.playbackSuppressionReason,
    )
    focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    TestPlayerRunHelper.advance(internalPlayer).untilPendingCommandsAreFullyHandled()

    assertTrue(player.isPlaying)
    assertEquals(expected = 1, actual = plays.size)
    assertEquals(
      expected = listOf<ListeningEvent.Source?>(ListeningEvent.Source.App),
      actual = playPlaces,
    )
  }

  @Test
  fun `paused, press play, the time after it counts for the place of the press`() = scope.runTest {
    setMediaItems(oneChapter())

    playFromOutside(ListeningEvent.Source.Headset)
    player.pause()
    playFromOutside(ListeningEvent.Source.Bluetooth)
    player.pause()
    playFromOutside(ListeningEvent.Source.Car)
    player.pause()
    every { commandSourceResolver.current() } returns null
    playFromTheApp(ListeningEvent.Source.App)

    assertEquals(
      expected =
        listOf<ListeningEvent.Source?>(
          ListeningEvent.Source.Headset,
          ListeningEvent.Source.Bluetooth,
          ListeningEvent.Source.Car,
          ListeningEvent.Source.App,
        ),
      actual = playPlaces,
    )
  }

  @Test
  fun `the sleep timer is set to the end of the chapter, the chapter ends, one night`() =
    scope.runTest {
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
        expected =
          listOf(ListeningTally(LocalDate.parse("2026-10-07"), bookId, "sleep_timer_night", 1)),
        actual = statsRepo.tallies,
      )
    }

  @Test
  fun `analytics on, any of the above, nothing of it is reported`() = scope.runTest {
    val events = mutableListOf<String>()
    val params = mutableListOf<Map<String, String>>()
    every { analytics.event(capture(events), capture(params)) } just Runs
    val chapter =
      chapter(
        ChapterMark(startMs = 0, endMs = 1_000, name = null),
        ChapterMark(startMs = 1_000, endMs = 2_000, name = null),
      )
    setMediaItems(listOf(chapter))
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    playFromOutside(ListeningEvent.Source.Headset)
    TestPlayerRunHelper.runUntilPlayWhenReady(internalPlayer, false)
    shadowOf(Looper.getMainLooper()).idle()
    advanceUntilIdle()

    assertEquals(expected = 1, actual = statsRepo.tallies.size)
    assertEquals(
      expected = listOf<ListeningEvent.Source?>(ListeningEvent.Source.Headset),
      actual = playPlaces,
    )
    assertEquals(expected = listOf("play"), actual = events)
    assertEquals(
      expected = setOf("volume_boost", "skip_silence", "speed", "source", "book_from"),
      actual = params.single().keys,
    )
    verify(exactly = 0) { analytics.setUserProperty(any(), any()) }
    verify(exactly = 0) { analytics.screenView(any()) }
  }

  @Test
  fun `an audiobookshelf book, press play, play from audiobookshelf`() = scope.runTest {
    setMediaItems(oneChapter(), bookId = BookId("abs://item/an-item"))

    playFromTheApp(ListeningEvent.Source.App)

    assertEquals(expected = "audiobookshelf", actual = plays.single()["book_from"])
  }

  @Test
  fun `a private feed reports only its source kind when playback starts`() = scope.runTest {
    setMediaItems(oneChapter(), bookId = BookId("podcast://series/rss/private/one"))
    playFromTheApp(ListeningEvent.Source.App)
    val values = plays.single()
    assertEquals("rss", values["book_from"])
    assertFalse(values.values.any { it.contains("private") })
  }

  @Test
  fun `an audio series, press play, play from a series`() = scope.runTest {
    setMediaItems(oneChapter(), bookId = BookId("podcast://series/wolf-359"))

    playFromTheApp(ListeningEvent.Source.App)

    assertEquals(expected = "series", actual = plays.single()["book_from"])
  }

  @Test
  fun `bookmarks screen, playing, tap a bookmark, no second play`() = scope.runTest {
    setMediaItems(oneChapter())
    player.prepare()
    awaitReady()
    playFromTheApp(ListeningEvent.Source.App)

    player.seekTo(0, 10_000)
    player.play()

    assertEquals(expected = 1, actual = plays.size)
  }

  private fun playFromTheApp(source: ListeningEvent.Source) {
    player.playFrom(source)
  }
}
