package voice.core.playback.player

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import java.io.FileNotFoundException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import voice.core.analytics.api.Analytics
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ChapterMark
import voice.core.data.ListeningEvent
import voice.core.data.ListeningTally
import voice.core.data.MarkData
import voice.core.data.ReadingProgress
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ListeningHistoryRepo
import voice.core.data.repo.withFiles
import voice.core.data.store.CurrentBookStore
import voice.core.playback.AutoRewindAmountStore
import voice.core.playback.FileChangeResult
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LoadedBookProgress
import voice.core.playback.MediaControllerConnection
import voice.core.playback.MemoryDataStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.RemotePosition
import voice.core.playback.RemotePositionResult
import voice.core.playback.RemoteProgress
import voice.core.playback.RemoteProgressImpl
import voice.core.playback.SeekTimeStore
import voice.core.playback.history.AutomaticPauseRecorder
import voice.core.playback.history.CommandSource
import voice.core.playback.history.CommandSourceResolver
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.misc.VolumeGain
import voice.core.playback.misc.VolumeGainSetter
import voice.core.playback.nextChapterTarget
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.previousChapterIndex
import voice.core.playback.session.ActivePlayback
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.currentBookId
import voice.core.playback.session.realChapterId
import voice.core.playback.session.search.book
import voice.core.playback.session.toMediaIdOrNull
import voice.core.playback.stats.ListeningSessionRecorder
import voice.core.playback.stats.ListeningTallyRecorder
import voice.core.playback.stats.MemoryListeningStatsRepo
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerState

@RunWith(AndroidJUnit4::class)
class VoicePlayerTest {

  private val seekTimeStore = spyk(MemoryDataStore(2.seconds))
  private val autoRewindAmountStore = spyk(MemoryDataStore(2.seconds))
  private val lastPlaybackSpeedStore = MemoryDataStore(1F)

  private val internalPlayer =
    TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
      .setMaxSeekToPreviousPositionMs(2_000)
      .setMediaSourceFactory(
        mockk {
          every { createMediaSource(any()) } answers
            {
              val mediaItem = arg<MediaItem>(0)
              val mediaId = mediaItem.mediaId
              val chapter =
                currentBook.chapters.single {
                  it.id == mediaId.toMediaIdOrNull()!!.realChapterId
                }
              FakeMediaSource(
                FakeTimeline(
                  FakeTimeline.TimelineWindowDefinition.Builder()
                    .setPeriodCount(1)
                    .setSeekable(true)
                    .setDurationUs(TimeUnit.MILLISECONDS.toMicros(chapter.duration))
                    .setMediaItem(mediaItem)
                    .build(),
                ),
              )
            }
        },
      )
      .build()

  private val scope = TestScope()
  private val mediaItemProvider =
    spyk(
      MediaItemProvider(
        mockk(),
        ApplicationProvider.getApplicationContext(),
        mockk(relaxed = true),
        mockk(),
      ),
    )
  private val bookId = BookId(Uuid.random().toString())
  private val currentBookStore = MemoryDataStore<BookId?>(bookId)
  private var beforeSelection: () -> Unit = {}
  private lateinit var currentBook: Book
  private val sleepTimer = FakeSleepTimer()
  private val historyEvents = mutableListOf<ListeningEvent>()
  private val historyRepo =
    mockk<ListeningHistoryRepo> {
      coEvery { add(capture(historyEvents)) } just Runs
    }
  private val plays = mutableListOf<Map<String, String>>()
  private val analytics =
    mockk<Analytics>(relaxUnitFun = true) {
      every { event("play", capture(plays)) } just Runs
    }
  private val chapterMarkPlayer = ChapterMarkPlayer(internalPlayer)
  private val commandSourceResolver =
    mockk<CommandSourceResolver> { every { current() } returns null }
  private val clock =
    object : Clock {
      override fun now(): Instant = Instant.parse("2026-10-07T10:00:00Z")
    }
  private val statsRepo = MemoryListeningStatsRepo()
  private val historyRecorder =
    ListeningHistoryRecorder(
      repo = historyRepo,
      clock = clock,
      scope = scope,
      tally =
        ListeningTallyRecorder(
          repo = statsRepo,
          clock = clock,
          zone = { ZoneId.of("Europe/Berlin") },
          scope = scope,
        ),
    )
  private val playPlaces = mutableListOf<ListeningEvent.Source?>()
  private val listeningSessionRecorder =
    mockk<ListeningSessionRecorder> {
      every { playPressed(captureNullable(playPlaces)) } just Runs
    }
  private val repository =
    mockk<BookRepository> {
      coEvery { get(bookId) } answers { currentBook }
      coEvery { updateBook(any(), any()) } answers
        {
          currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
        }
    }
  private val playState = PlayStateManager()
  private val coordinator = PlaybackCoordinator(playState, historyRecorder)
  private val loadedProgress = LoadedBookProgress(repository, coordinator)
  private val remoteProgress =
    RemoteProgressImpl(
      repository,
      coordinator,
      loadedProgress,
      LastPlaybackSpeedStore(lastPlaybackSpeedStore),
    )
  private val updater = PositionUpdater(repository, scope.backgroundScope, playState, coordinator)
  private lateinit var session: MediaSession
  private lateinit var sessionController: MediaController
  private lateinit var activePlayback: ActivePlayback
  private val player =
    VoicePlayer(
      player = chapterMarkPlayer,
      mediaItemProvider = mediaItemProvider,
      repo = repository,
      positionUpdater = updater,
      seekTimeStore = SeekTimeStore(seekTimeStore),
      autoRewindAmountStore = AutoRewindAmountStore(autoRewindAmountStore),
      lastPlaybackSpeedStore = LastPlaybackSpeedStore(lastPlaybackSpeedStore),
      scope = scope,
      volumeGain = VolumeGain(VolumeGainSetter()),
      sleepTimer = sleepTimer,
      currentBookStore = CurrentBookStore(currentBookStore) { true },
      analytics = analytics,
      historyRecorder = historyRecorder,
      commandSourceResolver = commandSourceResolver,
      listeningSessionRecorder = listeningSessionRecorder,
    )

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
      val wait = CompletableDeferred<Duration>()
      every { seekTimeStore.data } returns flow { emit(wait.await()) }
      val command = async { app.withBook(book.id) { fastForward(ListeningEvent.Source.Widget) } }
      runCurrent()
      assertFalse(command.isCompleted)
      activePlayback.detach()
      wait.complete(2.seconds)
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
  fun `a server chapter edit keeps a headset skip waiting for its interval`() = scope.runTest {
    val id = BookId("abs://item/account/story")
    setMediaItems(oneChapter(), bookId = id, positionInChapter = 5_000)
    player.prepare()
    awaitReady()
    withAppController { app ->
      val delay = CompletableDeferred<Duration>()
      every { seekTimeStore.data } returns flow { emit(delay.await()) }
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      player.seekToNext()
      runCurrent()
      val edited = currentBook.chapters.single().copy(markData = listOf(MarkData(0, "Opening")))
      currentBook = book(listOf(edited), id)
      coEvery { repository.get(id) } answers { currentBook }
      app.refreshSeries(id)
      runCurrent()
      delay.complete(2.seconds)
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
    scope.runTest {
      setMediaItems(twoChaptersOfAMinute())
      seekTimeStore.updateData { 20.seconds }
      player.seekTo(1, 49_999)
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
  fun `rewind in the app uses the live end while a save is pending`() =
    rewindFinishedBook(ListeningEvent.Source.App)

  @Test
  fun `rewind on a headset uses the live end while a save is pending`() =
    rewindFinishedBook(ListeningEvent.Source.Headset)

  @Test
  fun `a pending headset restart cannot replace a newly loaded playlist`() = scope.runTest {
    finishBook()
    val old = currentBook
    val read = CompletableDeferred<Book>()
    coEvery { repository.get(bookId) } coAnswers { read.await() }
    every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
    player.play()
    runCurrent()
    assertEquals(1, player.pendingSeeks)
    player.pause()
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 30_000)
    player.prepare()
    awaitReady()
    read.complete(old)
    runCurrent()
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

      assertEquals(RemotePositionResult.Applied, result.await())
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
      assertEquals(RemotePositionResult.Retry, remoteProgress.apply(book.remoteJump()))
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
        assertEquals(RemotePositionResult.Applied, remoteProgress.apply(book.remoteJump()))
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
      assertEquals(RemotePositionResult.Applied, sync.await())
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
      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(book.remoteJump()))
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
      assertEquals(RemotePositionResult.LocalChange, result)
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
      assertEquals(RemotePositionResult.LocalChange, remoteProgress.apply(book.remoteJump()))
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
  fun `a delayed skip does not block sync or move the next book`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    val delay = CompletableDeferred<Duration>()
    every { seekTimeStore.data } returns flow { emit(delay.await()) }
    every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
    player.seekToNext()
    runCurrent()
    assertEquals(1, player.pendingSeeks)
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 30_000, bookId = BookId("second"))
    player.prepare()
    awaitReady()
    player.shouldHavePosition(0, 30_000)
    withAppController {
      val result = loadedProgress.applyIfLoaded(currentBook.remoteJump())
      delay.complete(20.seconds)
      runCurrent()
      assertEquals(RemotePositionResult.Applied, result)
      assertEquals(0, player.pendingSeeks)
      player.shouldHavePosition(1, 20_000)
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
  fun `a book first played on another device starts at the local default speed`() = scope.runTest {
    currentBook = book(twoChaptersOfAMinute(), bookId)
    lastPlaybackSpeedStore.updateData { 1.75F }
    coEvery { repository.updateBooks(setOf(bookId), any()) } answers
      {
        currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
      }

    assertEquals(RemotePositionResult.Applied, remoteProgress.apply(currentBook.remoteJump()))
    assertEquals(80_000L, currentBook.position)
    assertEquals(1.75F, currentBook.content.playbackSpeed)
  }

  @Test
  fun `a failed write for an unloaded book returns Retry`() = scope.runTest {
    val book = book(twoChaptersOfAMinute(), bookId)
    currentBook = book
    coEvery { repository.updateBooks(any(), any()) } throws
      android.database.sqlite.SQLiteFullException()
    assertEquals(RemotePositionResult.Retry, remoteProgress.apply(book.remoteJump()))
  }

  @Test
  fun `a failed batch leaves the loaded import applied`() = scope.runTest {
    withPausedBook { _, loaded ->
      val other = book(twoChaptersOfAMinute(), BookId("other"))
      coEvery { repository.get(other.id) } returns other
      coEvery { repository.updateBooks(setOf(other.id), any()) } answers
        {
          val changed = other.update(secondArg<(BookContent) -> BookContent>())
          assertEquals(80_000L, changed.position)
          throw android.database.sqlite.SQLiteFullException()
        }
      val results = remoteProgress.apply(listOf(loaded.remoteJump(), other.remoteJump()))
      assertEquals(RemotePositionResult.Applied, results[loaded.id])
      assertEquals(RemotePositionResult.Retry, results[other.id])
      assertEquals(80_000L, currentBook.position)
    }
  }

  @Test
  fun `a local seek during an import permits the next position import`() = scope.runTest {
    withPausedBook { _, book ->
      beforePositionWrite(book) { player.seekTo(0, 25_000) }
      assertEquals(RemotePositionResult.LocalChange, remoteProgress.apply(book.remoteJump()))
      awaitReady()
      runCurrent()
      assertEquals(25_000L, currentBook.position)
      val fresh = currentBook.remoteJump(40_000).copy(playedAt = Clock.System.now() + 30.seconds)
      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(fresh))
      awaitReady()
      player.shouldHavePosition(1, 40_000)
      assertEquals(100_000L, currentBook.position)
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

      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(remote))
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
      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(remote))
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

      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(book.remoteJump()))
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

  private fun TestScope.delayConnection(
    app: PlayerControllerImpl,
  ): CompletableDeferred<MediaController> {
    val pending = CompletableDeferred<MediaController>()
    every { app.connection } returns MediaControllerConnection(backgroundScope) { pending }
    return pending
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

  private fun TestScope.runControllerCommands() {
    runCurrent()
    shadowOf(Looper.getMainLooper()).idle()
    runCurrent()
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
  fun `a reset cancels a headset skip that still waits for the skip interval`() = scope.runTest {
    withPausedBook { app, book ->
      val interval = CompletableDeferred<Duration>()
      every { seekTimeStore.data } returns flow { emit(interval.await()) }
      player.seekToNext()
      runCurrent()
      assertEquals(1, player.pendingSeeks)

      app.markBook(book.id, BookCategory.NOT_STARTED)
      interval.complete(20.seconds)
      runCurrent()
      awaitReady()
      player.shouldHavePosition(0, 0)
      assertFalse(player.playWhenReady)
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
      assertEquals(RemotePositionResult.LocalChange, result)
      assertTrue(currentBook.content.lastPlayedAt > book.content.lastPlayedAt)
      updater.flushPositionNow()
      assertEquals(0L, currentBook.position)
      assertEquals(0 to 0L, player.currentMediaItemIndex to player.currentPosition)
    }
  }

  private fun TestScope.finishBook() {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, currentChapter = chapters.last(), positionInChapter = 59_000)
    player.prepare()
    awaitReady()
    TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test
  fun `a remote jump after playback ends accepts a different decoder duration`() = scope.runTest {
    withAppController {
      finishBook()
      runCurrent()
      val old = currentBook.chapters
      currentBook =
        currentBook.copy(chapters = listOf(old.first(), old.last().copy(duration = 60_008)))

      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(currentBook.remoteJump()))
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
  fun `a local seek after the sync reads the player keeps its place`() = scope.runTest {
    withPausedBook { _, book ->
      listOf(0 to 25_000L, 1 to 0L).forEach { (chapter, time) ->
        player.seekTo(chapter, time)
        assertEquals(
          RemotePositionResult.LocalChange,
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
        RemotePositionResult.LocalChange,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      TestPlayerRunHelper.advance(internalPlayer).untilPosition(0, 1_000)
      assertTrue(player.playWhenReady)
      assertEquals(1F, player.playbackParameters.speed)
      assertTrue(historyEvents.none { it.source == ListeningEvent.Source.OtherDevice })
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
  fun `sleep timer history uses live or saved progress without a controller`() = scope.runTest {
    withPausedBook { app, book ->
      player.seekTo(0, 25_000)
      shadowOf(Looper.getMainLooper()).idle()
      runCurrent()
      currentBook = book
      app.record(ListeningEvent.Type.SleepTimerStarted, ListeningEvent.Source.App)
      runCurrent()
      activePlayback.detach()
      app.record(ListeningEvent.Type.SleepTimerEnded, ListeningEvent.Source.SleepTimer)
      runCurrent()
      assertEquals(listOf(25_000L, 0L), historyEvents.map { it.time })
      verify(exactly = 0) {
        val _ = app.connection
      }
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
      assertEquals(RemotePositionResult.Applied, loadedProgress.applyIfLoaded(book.remoteJump()))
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
        null,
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
      assertEquals(RemotePositionResult.Applied, loadedProgress.applyIfLoaded(book.remoteJump()))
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
        null,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      player.shouldHavePosition(0, 5_000)
      assertEquals(1.25F, player.playbackParameters.speed)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `changing speed in the app before sync keeps the new speed and takes the remote position`() =
    scope.runTest {
      withPausedBook { app, book ->
        app.setSpeed(bookId, 1.25F)
        assertEquals(
          RemotePositionResult.Applied,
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
        assertEquals(RemotePositionResult.Applied, remoteProgress.apply(book.remoteJump()))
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
        null,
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
        RemotePositionResult.Applied,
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
        RemotePositionResult.LocalChange,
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
          RemotePositionResult.Applied,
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
        RemotePositionResult.Applied,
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
        assertEquals(RemotePositionResult.Applied, remoteProgress.apply(remote))
        awaitReady()
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        updater.flushPositionNow()
        assertEquals(80_000L, currentBook.position)
        assertEquals(1F, currentBook.content.playbackSpeed)
        assertEquals(remote.playedAt, currentBook.content.lastPlayedAt)
        assertEquals(
          RemotePositionResult.AlreadyCurrent,
          remoteProgress.apply(remote.copy(book = currentBook)),
        )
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
        assertEquals(RemotePositionResult.Applied, remoteProgress.apply(first))
        awaitReady()
        player.setPlaybackSpeed(1.25F)
        runCurrent()
        val next = first.copy(book = currentBook, playedAt = first.playedAt + 30.seconds)
        assertEquals(RemotePositionResult.AlreadyCurrent, remoteProgress.apply(next))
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
      assertEquals(RemotePositionResult.Retry, remoteProgress.apply(remote))
      assertEquals(book, currentBook)
      shadowOf(Looper.getMainLooper()).idle()
      player.shouldHavePosition(0, 0)
      assertTrue(historyEvents.isEmpty())

      player.setPlaybackSpeed(1.25F)
      runCurrent()
      assertEquals(1.25F, currentBook.content.playbackSpeed)

      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(remote))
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
      assertEquals(RemotePositionResult.Retry, remoteProgress.apply(remote))
      shadowOf(Looper.getMainLooper()).idle()
      updater.flushPositionNow()
      coVerify(exactly = 1) { repository.updateBook(book.id, any()) }
      afterPositionWrite(book) { withContext(Dispatchers.Main) { updater.release() } }
      assertEquals(
        RemotePositionResult.Applied,
        remoteProgress.apply(book.remoteJump(30_000)),
      )
      assertEquals(90_000L, currentBook.position)
      runCurrent()
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a pending headset skip protects a paused book after the app disconnects`() = scope.runTest {
    withPausedBook { _, book ->
      val delay = CompletableDeferred<Duration>()
      every { seekTimeStore.data } returns flow { emit(delay.await()) }
      every { commandSourceResolver.current() } returns CommandSource(ListeningEvent.Source.Headset)
      player.seekToNext()
      runCurrent()
      assertEquals(
        RemotePositionResult.LocalChange,
        loadedProgress.applyIfLoaded(book.remoteJump()),
      )
      delay.complete(20.seconds)
      runCurrent()
      player.shouldHavePosition(0, 20_000)
      assertEquals(1F, player.playbackParameters.speed)
      assertEquals(ListeningEvent.Source.Headset, historyEvents.single().source)
    }
  }

  @Test
  fun `a pause blocks sync only until automatic rewind finishes`() = scope.runTest {
    setMediaItems(twoChaptersOfAMinute(), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    withAppController { _ ->
      val delay = CompletableDeferred<Duration>()
      every { autoRewindAmountStore.data } returns flow { emit(delay.await()) }
      player.play()
      player.pause()
      runCurrent()
      assertEquals(
        RemotePositionResult.LocalChange,
        loadedProgress.applyIfLoaded(currentBook.remoteJump()),
      )
      delay.complete(5.seconds)
      runCurrent()
      player.shouldHavePosition(0, 10_000)
      assertEquals(
        RemotePositionResult.Applied,
        loadedProgress.applyIfLoaded(currentBook.remoteJump()),
      )
      player.shouldHavePosition(1, 20_000)
    }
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
  fun `a pending widget command blocks sync before the controller connects`() = scope.runTest {
    withPausedBook { app, book ->
      val pending = CompletableDeferred<MediaController>()
      every { app.connection } returns MediaControllerConnection(backgroundScope) { pending }
      app.playSelected(bookId, ListeningEvent.Source.Widget)
      runCurrent()
      assertEquals(
        RemotePositionResult.LocalChange,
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
      assertEquals(RemotePositionResult.LocalChange, result)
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
      assertEquals(RemotePositionResult.Applied, loadedProgress.applyIfLoaded(book.remoteJump()))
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

      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(book.remoteJump()))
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
        RemotePositionResult.LocalChange,
        loadedProgress.applyIfLoaded(replacement.remoteJump()),
      )
      player.shouldHavePosition(0, 0)
      assertTrue(historyEvents.isEmpty())
    }
  }

  @Test
  fun `a remote jump to the end keeps the file duration and time at the last mark`() =
    scope.runTest {
      withPausedBook { _, book ->
        val remote = book.remoteJump(60_000)
        assertEquals(RemotePositionResult.Applied, loadedProgress.applyIfLoaded(remote))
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
      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(book.remoteJump()))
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
      assertEquals(RemotePositionResult.Applied, remoteProgress.apply(book.remoteJump()))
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

      assertEquals(RemotePositionResult.LocalChange, result)
      assertEquals(book, currentBook)
    }
  }

  @Test
  fun `a local jump while saving a remote jump wins even after the player reports again`() =
    scope.runTest {
      withPausedBook { _, book ->
        beforePositionWrite(book) { player.seekTo(0, 25_000) }
        val remote = book.remoteJump()
        assertEquals(RemotePositionResult.LocalChange, remoteProgress.apply(remote))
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
      assertEquals(RemotePositionResult.Applied, sync.await())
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
      assertEquals(RemotePositionResult.Applied, sync.await())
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
      assertEquals(RemotePositionResult.Applied, sync.await())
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
      assertEquals(RemotePositionResult.Applied, sync.await())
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
  fun `after a cold speed change a newer place still arrives and a local seek still counts`() =
    scope.runTest {
      val saved = book(twoChaptersOfAMinute(), bookId)
      currentBook = saved
      withAppController { app ->
        app.setSpeed(bookId, 1.25F)
        runControllerCommands()
        awaitReady()
        val remote = saved.remoteJump()
        assertEquals(RemotePositionResult.Applied, remoteProgress.apply(remote))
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
        assertEquals(RemotePositionResult.Applied, sync.await())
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
      assertEquals(RemotePositionResult.Applied, sync.await())
      assertEquals(2F, currentBook.content.gain)
      assertEquals(80_000L, currentBook.position)
      assertEquals(1F, currentBook.content.playbackSpeed)
    }
  }

  private fun afterPositionWrite(book: Book, command: suspend () -> Unit) {
    var pending = true
    coEvery { repository.updateBook(book.id, any()) } coAnswers
      {
        currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
        if (pending) {
          pending = false
          command()
        }
      }
  }

  private fun beforePositionWrite(book: Book, command: suspend () -> Unit) {
    var pending = true
    coEvery { repository.updateBook(book.id, any()) } coAnswers
      {
        val update = secondArg<(BookContent) -> BookContent>()
        withContext(Dispatchers.Main) {
          if (pending) {
            pending = false
            command()
          }
          currentBook = currentBook.update(update)
        }
      }
  }

  private suspend fun RemoteProgress.apply(position: RemotePosition) =
    apply(listOf(position)).getValue(position.book.id)

  private fun Book.remoteJump(time: Long = 20_000) =
    RemotePosition(
      this,
      ReadingProgress.InProgress(BookPosition(chapters.last().id, time)),
      Instant.fromEpochSeconds(123),
    )

  private suspend fun TestScope.withPausedBook(
    playbackSpeed: Float = 1F,
    block: suspend (PlayerControllerImpl, Book) -> Unit,
  ) {
    setMediaItems(twoChaptersOfAMinute(), playbackSpeed = playbackSpeed)
    player.prepare()
    awaitReady()
    withAppController { block(it, currentBook) }
  }

  private suspend fun withAppController(block: suspend (PlayerControllerImpl) -> Unit) {
    val context = ApplicationProvider.getApplicationContext<Application>()
    session = MediaSession.Builder(context, player).build()
    val connection = MediaController.Builder(context, session.token).buildAsync()
    try {
      shadowOf(Looper.getMainLooper()).idle()
      sessionController = connection.await()
      val app =
        spyk(
          PlayerControllerImpl(
            context = context,
            currentBookStoreId =
              CurrentBookStore(currentBookStore) {
                beforeSelection()
                repository.get(it)?.content?.isActive == true
              },
            lastPlaybackSpeedStore = LastPlaybackSpeedStore(lastPlaybackSpeedStore),
            sleepTimer = lazyOf(sleepTimer),
            bookRepository = repository,
            coordinator = coordinator,
            mediaItemProvider = mediaItemProvider,
            historyRecorder = historyRecorder,
          ),
        )
      every { app.connection } returns
        MediaControllerConnection(scope.backgroundScope) { CompletableDeferred(sessionController) }

      updater.attachTo(internalPlayer)
      activePlayback =
        ActivePlayback(app, player, updater, mediaItemProvider, historyRecorder, coordinator)
      activePlayback.attach()
      Dispatchers.setMain(StandardTestDispatcher(scope.testScheduler))
      block(app)
    } finally {
      Dispatchers.resetMain()
      MediaController.releaseFuture(connection)
      session.release()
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

  private fun oneChapter(): List<Chapter> =
    listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null)))

  private fun startOfTheBook(): PlaybackPosition =
    PlaybackPosition(currentBook.id, currentBook.content.currentChapter, 0)

  private fun playFromTheApp(source: ListeningEvent.Source) {
    player.playFrom(source)
  }

  private fun playFromOutside(source: ListeningEvent.Source) {
    every { commandSourceResolver.current() } returns CommandSource(source)
    player.play()
  }

  private fun TestScope.setMediaItems(
    chapters: List<Chapter>,
    currentChapter: Chapter = chapters.first(),
    positionInChapter: Long = 0,
    playbackSpeed: Float = 1F,
    lastPlayedAt: Instant = Instant.fromEpochMilliseconds(0),
    gain: Float = 0F,
    skipSilence: Boolean = false,
    bookId: BookId = this@VoicePlayerTest.bookId,
  ) {
    currentBook =
      book(chapters, bookId).update {
        it.copy(
          currentChapter = currentChapter.id,
          positionInChapter = positionInChapter,
          status =
            if (currentChapter == chapters.first() && positionInChapter == 0L)
              BookCategory.NOT_STARTED
            else BookCategory.CURRENT,
          playbackSpeed = playbackSpeed,
          lastPlayedAt = lastPlayedAt,
          gain = gain,
          skipSilence = skipSilence,
        )
      }
    player.applySettings(currentBook.content)
    val items = mediaItemProvider.mediaItemsWithStartPosition(currentBook)
    player.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
    runCurrent()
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

  private fun chapter(vararg marks: ChapterMark): Chapter {
    return Chapter(
      id = ChapterId(Uuid.random().toString()),
      name = "chapter",
      duration = marks.maxOf { it.endMs },
      fileLastModified = Instant.fromEpochMilliseconds(0),
      markData =
        marks.map {
          MarkData(it.startMs, it.name ?: "mark ")
        },
      fileSize = 0,
    )
  }

  private fun TestScope.awaitPreparedSkip() {
    awaitSkip()
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(internalPlayer)
    runControllerCommands()
  }

  private fun TestScope.awaitSkip() {
    shadowOf(Looper.getMainLooper()).idle()
    runCurrent()
    awaitReady()
    shadowOf(Looper.getMainLooper()).idle()
    runCurrent()
    shadowOf(Looper.getMainLooper()).idle()
  }

  private fun awaitReady() {
    TestPlayerRunHelper.runUntilPlaybackState(internalPlayer, Player.STATE_READY)
  }

  @IgnorableReturnValue
  private fun Player.shouldHavePosition(
    currentMediaItemIndex: Int,
    currentPosition: Long,
  ): Player {
    scope.advanceUntilIdle()
    assertEquals(expected = currentMediaItemIndex, actual = this.currentMediaItemIndex)
    assertEquals(expected = currentPosition, actual = this.currentPosition)
    return this
  }

  private fun twelveChapters(): Chapter {
    return chapter(
      *Array(11) { ChapterMark(startMs = it * 1_000L, endMs = it * 1_000L + 999, name = null) },
      ChapterMark(startMs = 11_000, endMs = 31_000, name = null),
    )
  }

  private fun twoChaptersOfAMinute(): List<Chapter> {
    return List(2) { chapter(ChapterMark(startMs = 0, endMs = 60_000, name = null)) }
  }

  private fun Player.next() {
    val (index, positionMs) = nextChapterTarget() ?: return
    seekTo(index, positionMs)
  }
}
