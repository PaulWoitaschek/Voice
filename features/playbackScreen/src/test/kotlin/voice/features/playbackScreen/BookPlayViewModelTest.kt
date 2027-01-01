package voice.features.playbackScreen

import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.ServerLibrary
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Bookmark
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.ListeningEvent
import voice.core.data.MarkData
import voice.core.data.repo.BookmarkRepo
import voice.core.featureflag.MemoryFeatureFlag
import voice.core.kioskmode.KioskModeDemoData
import voice.core.kioskmode.KioskModeFeatureFlag
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlaybackError
import voice.core.playback.PlaybackFailure
import voice.core.playback.PlayerController
import voice.core.playback.SeekTimeStore
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.overlay
import voice.core.playback.playstate.PlayStateManager
import voice.core.sleeptimer.ChapterTarget
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerMode.TimedWithDuration
import voice.core.sleeptimer.SleepTimerPreference
import voice.core.sleeptimer.SleepTimerPreferenceStore
import voice.core.sleeptimer.SleepTimerState
import voice.core.store.Store
import voice.features.playbackScreen.batteryOptimization.BatteryOptimization
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

class BookPlayViewModelTest {

  @BeforeTest
  fun setMainDispatcher() {
    Dispatchers.setMain(UnconfinedTestDispatcher(scope.testScheduler))
  }

  @AfterTest
  fun resetMainDispatcher() {
    Dispatchers.resetMain()
  }

  private val scope = TestScope()
  private val clock = TestClock()
  private val historyRecorder =
    ListeningHistoryRecorder(
      repo = mockk(relaxed = true),
      clock = clock,
      scope = scope,
      tally = mockk(relaxUnitFun = true),
    )
  private val sleepTimerDataStore = Store(SleepTimerPreference.Default.copy(duration = 5.minutes))
  private val book = book()
  private val sleepTimer =
    mockk<SleepTimer> {
      val stateFlow = MutableStateFlow<SleepTimerState>(SleepTimerState.Disabled)
      every {
        state
      } returns stateFlow
      every {
        enable(any())
      } answers
        {
          stateFlow.value =
            when (val mode = firstArg<SleepTimerMode>()) {
              is TimedWithDuration -> SleepTimerState.Enabled.WithDuration(mode.duration)
              SleepTimerMode.TimedWithDefault ->
                SleepTimerState.Enabled.WithDuration(
                  runBlocking { sleepTimerDataStore.data.first() }.duration,
                )
              is SleepTimerMode.EndOfChapter ->
                SleepTimerState.Enabled.WithEndOfChapter(mode.chapter)
            }
        }
      every {
        disable()
      } answers
        {
          stateFlow.value = SleepTimerState.Disabled
        }
    }

  private val player = mockk<PlayerController>(relaxUnitFun = true)
  private val serverLibrary = mockk<ServerLibrary>(relaxUnitFun = true)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val batteryOptimization =
    mockk<BatteryOptimization>(relaxUnitFun = true) {
      coEvery { shouldRequest() } returns false
    }
  private val bookmarkRepository =
    mockk<BookmarkRepo> {
      coEvery { addBookmarkAtBookPosition(book, any()) } returns
        Bookmark(
          bookId = book.id,
          chapterId = book.currentChapter.id,
          addedAt = Clock.System.now(),
          id = Bookmark.Id(Uuid.random()),
          time = 0L,
          title = null,
        )
    }
  private val viewModel by lazy { viewModel() }

  @Test
  fun `opening an Audiobookshelf book refreshes only that book`() = scope.runTest {
    val serverBook = book(id = BookId("abs://item/book"))
    val _ = viewModel(book = serverBook)
    runCurrent()

    verify(exactly = 1) { player.openBook(serverBook.id) }
    verify(exactly = 1) { serverLibrary.refreshBook(serverBook.id) }
    verify(exactly = 0) { serverLibrary.sync(any()) }
  }

  @Test
  fun `opening a local book or a free book skips Audiobookshelf`() = scope.runTest {
    val _ = viewModel(book = book(id = BookId("content://local/book")))
    val _ = viewModel(book = book(id = BookId("podcast://series/book")))
    runCurrent()

    verify(exactly = 0) { serverLibrary.refreshBook(any()) }
  }

  @Test
  fun sleepTimerValueChanging() = scope.runTest {
    fun assertDialogSleepTime(expected: Duration) {
      assertEquals(
        expected = BookPlayDialogViewState.SleepTimer(SleepTimerViewState(expected)),
        actual = viewModel.dialogState.value,
      )
    }

    viewModel.toggleSleepTimer()
    yield()
    assertDialogSleepTime(5.minutes)

    suspend fun incrementAndAssert(time: Duration) {
      viewModel.incrementSleepTime()
      yield()
      assertDialogSleepTime(time)
    }

    suspend fun decrementAndAssert(time: Duration) {
      viewModel.decrementSleepTime()
      yield()
      assertDialogSleepTime(time)
    }

    decrementAndAssert(4.minutes)
    decrementAndAssert(3.minutes)
    decrementAndAssert(2.minutes)
    decrementAndAssert(1.minutes)

    decrementAndAssert(1.minutes)

    incrementAndAssert(2.minutes)
    incrementAndAssert(3.minutes)
  }

  @Test
  fun `player, long-press the bookmark button, bookmark saved from the player`() = scope.runTest {
    viewModel.onBookmarkLongClick()
    runCurrent()

    verify(exactly = 1) { analytics.event("bookmark_saved", mapOf("from" to "player")) }
  }

  @Test
  fun sleepTimerSettingFixedValue() = scope.runTest {
    viewModel.toggleSleepTimer()
    viewModel.onAcceptSleepTime(10.minutes)
    assertEquals(expected = 5.minutes, actual = sleepTimerDataStore.data.first().duration)
    yield()
    verify(exactly = 1) {
      sleepTimer.enable(TimedWithDuration(10.minutes))
    }
    coVerify(exactly = 0) {
      val _ = bookmarkRepository.addBookmarkAtBookPosition(any(), any())
    }
  }

  @Test
  fun deactivateSleepTimer() = scope.runTest {
    viewModel.toggleSleepTimer()
    viewModel.onAcceptSleepTime(10.minutes)
    viewModel.toggleSleepTimer()
    yield()
    verifyOrder {
      sleepTimer.enable(TimedWithDuration(10.minutes))
      sleepTimer.disable()
    }
    assertIs<SleepTimerState.Disabled>(sleepTimer.state.value)
  }

  @Test
  fun `the 30-minute preset sets the automatic minutes to 30`() = scope.runTest {
    viewModel.toggleSleepTimer()
    viewModel.onAcceptSleepTime(30.minutes)
    runCurrent()

    assertEquals(expected = 30.minutes, actual = sleepTimerDataStore.data.first().autoSleepDuration)
  }

  @Test
  fun `the custom time of 25 minutes sets the automatic minutes to 25`() = scope.runTest {
    sleepTimerDataStore.updateData { it.copy(duration = 25.minutes) }
    viewModel.toggleSleepTimer()
    runCurrent()
    val customTime =
      assertIs<BookPlayDialogViewState.SleepTimer>(viewModel.dialogState.value)
        .viewState
        .customSleepTime
    viewModel.onAcceptSleepTime(customTime)
    runCurrent()

    assertEquals(
      expected = 25.minutes,
      actual = sleepTimerDataStore.data.first().autoSleepDuration,
    )
  }

  @Test
  fun `the 30-minute preset, then plus to 25 and the sheet closed without a start, sets the automatic minutes to 25`() =
    scope.runTest {
      sleepTimerDataStore.updateData { it.copy(duration = 24.minutes) }
      viewModel.toggleSleepTimer()
      viewModel.onAcceptSleepTime(30.minutes)
      runCurrent()
      viewModel.toggleSleepTimer()
      runCurrent()

      viewModel.toggleSleepTimer()
      runCurrent()
      viewModel.incrementSleepTime()
      runCurrent()
      viewModel.dismissDialog()

      assertEquals(
        expected = 25.minutes,
        actual = sleepTimerDataStore.data.first().autoSleepDuration,
      )
    }

  @Test
  fun `minus to 4 and the sheet closed without a start, sets the automatic minutes to 4`() =
    scope.runTest {
      viewModel.toggleSleepTimer()
      runCurrent()
      viewModel.decrementSleepTime()
      runCurrent()
      viewModel.dismissDialog()

      assertEquals(
        expected = 4.minutes,
        actual = sleepTimerDataStore.data.first().autoSleepDuration,
      )
    }

  @Test
  fun `plus to 25, then the 30-minute preset, the custom time stays 25`() = scope.runTest {
    sleepTimerDataStore.updateData { it.copy(duration = 24.minutes) }
    viewModel.toggleSleepTimer()
    runCurrent()
    viewModel.incrementSleepTime()
    runCurrent()
    viewModel.onAcceptSleepTime(30.minutes)
    runCurrent()

    assertEquals(expected = 25.minutes, actual = sleepTimerDataStore.data.first().duration)
  }

  @Test
  fun `plus to 25, then the 30-minute preset, sets the automatic minutes to 30`() = scope.runTest {
    sleepTimerDataStore.updateData { it.copy(duration = 24.minutes) }
    viewModel.toggleSleepTimer()
    runCurrent()
    viewModel.incrementSleepTime()
    runCurrent()
    viewModel.onAcceptSleepTime(30.minutes)
    runCurrent()

    assertEquals(expected = 30.minutes, actual = sleepTimerDataStore.data.first().autoSleepDuration)
  }

  @Test
  fun `the 30-minute preset, then end of chapter, keeps the automatic minutes at 30`() =
    scope.runTest {
      viewModel.toggleSleepTimer()
      viewModel.onAcceptSleepTime(30.minutes)
      runCurrent()
      viewModel.toggleSleepTimer()
      runCurrent()

      viewModel.toggleSleepTimer()
      runCurrent()
      viewModel.onAcceptSleepAtEndOfChapter()
      runCurrent()

      assertEquals(
        expected = 30.minutes,
        actual = sleepTimerDataStore.data.first().autoSleepDuration,
      )
    }

  @Test
  fun onCurrentChapterClickShowsDialogWithCorrectState() = scope.runTest {
    val _ = backgroundScope.launchStartedMolecule { viewModel.viewState() }
    viewModel.onCurrentChapterClick()
    runCurrent()

    val dialogState =
      assertIs<BookPlayDialogViewState.SelectChapterDialog>(viewModel.dialogState.value)

    assertEquals(
      expected =
        listOf(
          BookPlayDialogViewState.SelectChapterDialog.ItemViewState(
            start = PlaybackPosition(book.id, book.chapters[0].id, 0),
            number = 1,
            name = "Chapter Start",
            time = "0:00",
          ),
          BookPlayDialogViewState.SelectChapterDialog.ItemViewState(
            start = PlaybackPosition(book.id, book.chapters[0].id, 120000),
            number = 2,
            name = "Middle Section",
            time = "2:00",
          ),
          BookPlayDialogViewState.SelectChapterDialog.ItemViewState(
            start = PlaybackPosition(book.id, book.chapters[0].id, 240000),
            number = 3,
            name = null,
            time = "4:00",
          ),
          BookPlayDialogViewState.SelectChapterDialog.ItemViewState(
            start = PlaybackPosition(book.id, book.chapters[1].id, 0),
            number = 4,
            name = "Chapter Start",
            time = "5:00",
          ),
          BookPlayDialogViewState.SelectChapterDialog.ItemViewState(
            start = PlaybackPosition(book.id, book.chapters[1].id, 120000),
            number = 5,
            name = "Middle Section",
            time = "7:00",
          ),
          BookPlayDialogViewState.SelectChapterDialog.ItemViewState(
            start = PlaybackPosition(book.id, book.chapters[1].id, 240000),
            number = 6,
            name = null,
            time = "9:00",
          ),
        ),
      actual = dialogState.items,
    )
  }

  @Test
  fun `the open chapter list shows edited names and times and a tap seeks to the displayed chapter`() =
    scope.runTest {
      val books = MutableStateFlow(book)
      val viewModel = viewModel(bookFlow = books)
      val _ = backgroundScope.launchStartedMolecule { viewModel.viewState() }
      viewModel.onCurrentChapterClick()
      runCurrent()

      fun secondRow() =
        assertIs<BookPlayDialogViewState.SelectChapterDialog>(viewModel.dialogState.value).items[1]

      val old = secondRow()
      assertEquals("Middle Section", old.name)
      val first =
        book.chapters
          .first()
          .copy(markData = listOf(MarkData(0L, "Opening"), MarkData(90_000L, "Arrival")))
      books.value = book.copy(chapters = listOf(first, book.chapters.last()))
      runCurrent()

      val updated = secondRow()
      assertEquals("Arrival", updated.name)
      assertEquals("1:30", updated.time)
      viewModel.onChapterClick(old.start)
      verify(exactly = 0) { player.setPosition(any(), any(), any(), any()) }
      viewModel.onChapterClick(updated.start)
      verify(exactly = 1) {
        player.setPosition(book.id, 90_000L, first.id, ListeningEvent.Type.ChapterChange)
      }
      assertNull(viewModel.dialogState.value)
    }

  @Test
  fun `picking a chapter arms the sleep timer at the end of that chapter`() = scope.runTest {
    viewModel.onPickSleepChapter()
    runCurrent()

    val dialog = assertIs<BookPlayDialogViewState.SleepChapterDialog>(viewModel.dialogState.value)
    val item = dialog.items[2]

    viewModel.onSleepChapterClick(item.start)
    runCurrent()

    verify(exactly = 1) {
      sleepTimer.enable(
        SleepTimerMode.EndOfChapter(
          ChapterTarget(chapterId = item.start.chapterId, startMs = item.start.time),
        ),
      )
    }
    assertNull(viewModel.dialogState.value)
  }

  @Test
  fun `the sleep timer shows the time left until its chapter`() = scope.runTest {
    viewModel.onPickSleepChapter()
    runCurrent()

    val dialog = assertIs<BookPlayDialogViewState.SleepChapterDialog>(viewModel.dialogState.value)
    val item = dialog.items.last()

    viewModel.onSleepChapterClick(item.start)
    runCurrent()

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        runCurrent()
        assertEquals(
          expected =
            BookPlayViewState.SleepTimerViewState.Enabled.WithEndOfChapter(
              149_999.milliseconds,
            ),
          actual = expectMostRecentItem()!!.sleepTimerState,
        )
      }
  }

  @Test
  fun `dismissing the chapter picker returns to the sleep timer`() = scope.runTest {
    viewModel.toggleSleepTimer()
    runCurrent()

    viewModel.onPickSleepChapter()
    runCurrent()
    assertIs<BookPlayDialogViewState.SleepChapterDialog>(viewModel.dialogState.value)

    viewModel.dismissSleepChapterDialog()
    runCurrent()

    assertEquals(
      expected = BookPlayDialogViewState.SleepTimer(SleepTimerViewState(5.minutes)),
      actual = viewModel.dialogState.value,
    )
    verify(exactly = 0) { sleepTimer.enable(any()) }
  }

  @Test
  fun `overlay prefers live controller position`() {
    val persistedBook = book()
    val overlaidBook =
      persistedBook.overlay(
        LivePlaybackState(
          bookId = persistedBook.id,
          chapterId = persistedBook.chapters.first().id,
          positionMs = 1.minutes.inWholeMilliseconds,
          isPlaying = true,
          playbackSpeed = 1F,
        ),
      )

    assertEquals(
      expected = persistedBook.chapters.first().id,
      actual = overlaidBook.currentChapter.id,
    )
    assertEquals(
      expected = 1.minutes.inWholeMilliseconds,
      actual = overlaidBook.content.positionInChapter,
    )
  }

  @Test
  fun `the screen shows each failure until the book resumes`() = scope.runTest {
    val live = MutableStateFlow<LivePlaybackState?>(null)
    val viewModel = viewModel(livePlaybackFlow = live)
    val failed =
      LivePlaybackState(
        bookId = book.id,
        chapterId = book.chapters.first().id,
        positionMs = 0L,
        isPlaying = false,
        playbackSpeed = 1F,
        failure = PlaybackFailure(PlaybackError.Network, 1L),
      )

    backgroundScope
      .launchStartedMolecule { viewModel.viewState() }
      .test {
        assertNull(awaitItem())
        assertNull(awaitItem()!!.playbackFailure)
        live.value = failed
        assertEquals(failed.failure, awaitItem()!!.playbackFailure)
        val repeated = PlaybackFailure(PlaybackError.Network, 2L)
        live.value = failed.copy(failure = repeated)
        assertEquals(repeated, awaitItem()!!.playbackFailure)
        live.value =
          failed.copy(
            isPlaying = true,
            wantsPlayback = true,
            showsPauseButton = true,
            failure = null,
          )
        assertNull(awaitItem()!!.playbackFailure)
      }
  }

  @Test
  fun `viewState prefers live playback state when feature flag is enabled`() = scope.runTest {
    val persistedBook = book()
    val livePlaybackFlow = MutableStateFlow<LivePlaybackState?>(null)
    val viewModel =
      viewModel(
        book = persistedBook,
        livePlaybackFlow = livePlaybackFlow,
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertEquals(expected = 30.seconds, actual = awaitItem()!!.playedTime)

        livePlaybackFlow.value =
          LivePlaybackState(
            bookId = persistedBook.id,
            chapterId = persistedBook.chapters.first().id,
            positionMs = 1.minutes.inWholeMilliseconds,
            isPlaying = false,
            wantsPlayback = true,
            showsPauseButton = true,
            playbackSpeed = 1F,
          )

        val state = awaitItem()!!
        assertEquals(expected = true, actual = state.playing)
        assertEquals(expected = "Chapter Start", actual = state.chapterName)
        assertEquals(expected = 1.minutes, actual = state.playedTime)
      }
  }

  @Test
  fun `viewState falls back to manager play state when live playback is unavailable`() =
    scope.runTest {
      val viewModel =
        viewModel(
          livePlaybackFlow = MutableStateFlow(null),
          playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(book.id)),
        )

      backgroundScope
        .launchStartedMolecule {
          viewModel.viewState()
        }
        .test {
          assertEquals(expected = null, actual = awaitItem())
          val state = awaitItem()!!
          assertEquals(expected = true, actual = state.playing)
          assertEquals(expected = 30.seconds, actual = state.playedTime)
        }
    }

  @Test
  fun `viewState shows the last speed for a book that was never played`() = scope.runTest {
    val viewModel = viewModel(lastPlaybackSpeed = 1.5F)

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertEquals(expected = 1.5F, actual = awaitItem()!!.playbackSpeed)
      }
  }

  @Test
  fun `the speed sheet opens at the last speed for a book that was never played`() = scope.runTest {
    val viewModel = viewModel(lastPlaybackSpeed = 1.5F)

    viewModel.onPlaybackSpeedIconClick()
    runCurrent()

    assertEquals(
      expected = BookPlayDialogViewState.SpeedDialog(1.5F),
      actual = viewModel.dialogState.value,
    )
  }

  @Test
  fun `viewState shows the own speed of a played book`() = scope.runTest {
    val viewModel = viewModel(book = book(lastPlayedAtMillis = 1), lastPlaybackSpeed = 1.5F)

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertEquals(expected = 1F, actual = awaitItem()!!.playbackSpeed)
      }
  }

  @Test
  fun `viewState exposes progress through the whole book`() = scope.runTest {
    val viewModel = viewModel()

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        val state = awaitItem()!!
        assertEquals(expected = 7.5.minutes, actual = state.bookPlayedTime)
        assertEquals(expected = 10.minutes, actual = state.bookDuration)
        assertEquals(expected = 0.75F, actual = state.bookProgress)
        assertEquals(expected = 5, actual = state.chapterNumber)
        assertEquals(expected = 6, actual = state.chapterCount)
        assertEquals(expected = 6, actual = state.chapterSegments.size)
        assertEquals(
          expected = 1F,
          actual = state.chapterSegments.sum(),
          absoluteTolerance = 0.001F,
        )
      }
  }

  @Test
  fun `times picked in the player show again when a player opens again`() = scope.runTest {
    val playerTimes = Store(PlayerTimes())
    val picked = PlayerTimes(bookTimeListened = true, bookRealTimeLeft = true, seekBarLength = true)
    viewModel(playerTimes = playerTimes).onTimesChange { picked }
    runCurrent()

    backgroundScope
      .launchStartedMolecule {
        viewModel(playerTimes = playerTimes).viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertEquals(expected = picked, actual = awaitItem()!!.times)
      }
  }

  @Test
  fun `two quick taps on different times keep both choices`() = scope.runTest {
    val playerTimes = Store(PlayerTimes())
    val viewModel = viewModel(playerTimes = playerTimes)

    viewModel.onTimesChange { it.copy(bookTimeListened = !it.bookTimeListened) }
    viewModel.onTimesChange { it.copy(bookRealTimeLeft = !it.bookRealTimeLeft) }
    runCurrent()

    assertEquals(
      expected = PlayerTimes(bookTimeListened = true, bookRealTimeLeft = true),
      actual = playerTimes.data.first(),
    )
  }

  @Test
  fun `viewState uses currently playing demo book in kiosk mode`() = scope.runTest {
    val viewModel = viewModel(kioskMode = true)

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        val state = awaitItem()!!
        assertEquals(expected = KioskModeDemoData.currentlyPlaying.title, actual = state.title)
        assertEquals(
          expected = KioskModeDemoData.currentlyPlaying.chapter,
          actual = state.chapterName,
        )
        assertEquals(expected = KioskModeDemoData.currentlyPlaying.coverUrl, actual = state.cover)
      }
  }

  @Test
  fun `a big jump offers the way back`() = scope.runTest {
    val from =
      PlaybackPosition(
        bookId = book.id,
        chapterId = book.chapters[0].id,
        time = 2.5.minutes.inWholeMilliseconds,
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertNull(awaitItem()!!.jumpBack)

        historyRecorder.record(
          type = ListeningEvent.Type.ChapterChange,
          source = ListeningEvent.Source.App,
          position = from,
          to = from.copy(chapterId = book.chapters[1].id, time = 0),
        )
        val jumpBack = awaitItem()!!.jumpBack!!
        assertEquals(expected = "0:30", actual = jumpBack.time)
        assertEquals(expected = 2, actual = jumpBack.chapterNumber)
        assertEquals(expected = Duration.ZERO, actual = jumpBack.elapsed)

        viewModel.onJumpBackClick(jumpBack.id)
        runCurrent()
        verify(exactly = 1) {
          player.setPosition(
            bookId = book.id,
            time = from.time,
            id = from.chapterId,
            type = ListeningEvent.Type.JumpBack,
          )
        }

        viewModel.onJumpBackExpire(jumpBack.id)
        assertNull(awaitItem()!!.jumpBack)
      }
  }

  @Test
  fun `an older pill expiring keeps the newer jump`() = scope.runTest {
    val viewModel = viewModel()
    val start = PlaybackPosition(bookId = book.id, chapterId = book.chapters[0].id, time = 0)

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertNull(awaitItem()!!.jumpBack)

        historyRecorder.record(
          ListeningEvent.Type.BookmarkJump,
          ListeningEvent.Source.App,
          position = start,
        )
        val older = awaitItem()!!.jumpBack!!
        clock.advanceBy(9.seconds)
        historyRecorder.record(
          ListeningEvent.Type.BookmarkJump,
          ListeningEvent.Source.App,
          position = start.copy(time = 1000),
        )
        val newer = awaitItem()!!.jumpBack!!

        viewModel.onJumpBackExpire(older.id)
        expectNoEvents()
        assertEquals(
          expected = newer.id,
          actual = historyRecorder.lastJump.value?.at?.toEpochMilliseconds(),
        )
      }
  }

  @Test
  fun `the way back is not offered for a jump in another book`() = scope.runTest {
    val viewModel = viewModel()
    historyRecorder.record(
      type = ListeningEvent.Type.BookmarkJump,
      source = ListeningEvent.Source.App,
      position =
        PlaybackPosition(bookId = BookId("other"), chapterId = book.chapters[0].id, time = 0),
    )

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertNull(awaitItem()!!.jumpBack)
      }
  }

  @Test
  fun `opening a book while another plays shows the open book as paused`() = scope.runTest {
    val viewModel =
      viewModel(
        playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(BookId("other"))),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertEquals(expected = false, actual = awaitItem()!!.playing)
      }
    verify(exactly = 1) { player.openBook(book.id) }
  }

  @Test
  fun `play targets the open book and checks battery optimization when another book plays`() =
    scope.runTest {
      coEvery { batteryOptimization.shouldRequest() } returns true
      val viewModel =
        viewModel(
          playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(BookId("other"))),
        )

      viewModel.playPause()
      runCurrent()

      verify(exactly = 1) { player.playPause(book.id) }
      assertEquals(
        BookPlayViewEffect.RequestIgnoreBatteryOptimization,
        viewModel.viewEffects.first(),
      )
      coVerify { batteryOptimization.onBatteryOptimizationsRequested() }
    }

  @Test
  fun `pause targets the open book without checking battery optimization`() = scope.runTest {
    val viewModel =
      viewModel(playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(book.id)))

    viewModel.playPause()
    runCurrent()

    verify(exactly = 1) { player.playPause(book.id) }
    coVerify(exactly = 0) {
      val _ = batteryOptimization.shouldRequest()
    }
  }

  @Test
  fun `skips and chapter changes target the open book`() = scope.runTest {
    viewModel.fastForward()
    viewModel.rewind()
    viewModel.next()
    viewModel.previous()
    runCurrent()

    verifyOrder {
      player.openBook(book.id)
      player.fastForward(book.id)
      player.rewind(book.id)
      player.next(book.id)
      player.previous(book.id)
    }
  }

  @Test
  fun `a seek in the current mark reaches the player before the next tap`() = scope.runTest {
    val live = MutableStateFlow<LivePlaybackState?>(null)
    val viewModel = viewModel(livePlaybackFlow = live)
    val chapter = book.chapters.first().id
    backgroundScope
      .launchStartedMolecule { viewModel.viewState() }
      .test {
        assertNull(awaitItem())
        assertEquals(book.currentChapter.id, awaitItem()!!.chapterStart.chapterId)
        live.value = LivePlaybackState(book.id, chapter, 250_000, true, 1F)
        viewModel.seekTo(awaitItem()!!.chapterStart, 10.seconds)
        viewModel.playPause()

        verifyOrder {
          player.setPosition(book.id, 250_000, chapter)
          player.playPause(book.id)
        }
      }
  }

  @Test
  fun `the speed sheet changes the open book only when the speed changes`() = scope.runTest {
    viewModel.onPlaybackSpeedIconClick()
    runCurrent()
    verify(exactly = 0) { player.setSpeed(any(), any()) }

    viewModel.onPlaybackSpeedChanged(1.5F)
    runCurrent()

    verify(exactly = 1) { player.setSpeed(book.id, 1.5F) }
  }

  @Test
  fun `volume gain and skip silence target the open book`() = scope.runTest {
    viewModel.onVolumeGainChanged(Decibel(3F))
    viewModel.skipSilence(true)
    runCurrent()

    verify {
      player.setGain(book.id, Decibel(3F))
      player.skipSilence(book.id, true)
    }
  }

  @Test
  fun `a finished story can open the feed without playing anything`() = scope.runTest {
    val story = book(id = BookId("podcast://series/rss/feed/story"))
    val bookFlow = MutableStateFlow(story)
    val navigator = mockk<Navigator>(relaxUnitFun = true)
    val enabled = MutableStateFlow(true)
    val model =
      viewModel(book = story, bookFlow = bookFlow, navigator = navigator, audioSeries = enabled)

    backgroundScope
      .launchStartedMolecule { model.viewState() }
      .test {
        runCurrent()
        assertNull(expectMostRecentItem()!!.endAction)

        bookFlow.value = story.completed()
        runCurrent()
        assertEquals(BookPlayViewState.MoreFromFeed("Radio"), expectMostRecentItem()!!.endAction)
        model.onMoreFromFeedClick()
        runCurrent()

        enabled.value = false
        runCurrent()
        assertNull(expectMostRecentItem()!!.endAction)
        model.onMoreFromFeedClick()
        runCurrent()
      }
    verify(exactly = 1) {
      navigator.goTo(Destination.AddRssFeed(Origin.Default, sourceId = "feed"))
    }
    verify(exactly = 0) { player.playBook(any()) }
  }

  @Test
  fun `the next saved season takes priority over browsing its feed`() = scope.runTest {
    val first =
      book(id = BookId("podcast://series/rss/feed/one"), series = "Saga", part = "1").completed()
    val second =
      book(id = BookId("podcast://series/rss/feed/two"), series = "Saga", part = "2").notStarted()
    val books = MutableSharedFlow<List<Book>>()
    val model = viewModel(book = first, libraryFlow = books, audioSeries = MutableStateFlow(true))
    backgroundScope
      .launchStartedMolecule { model.viewState() }
      .test {
        runCurrent()
        assertNull(expectMostRecentItem()!!.endAction)

        books.emit(listOf(first, second))
        runCurrent()
        assertEquals(
          second.id,
          assertIs<BookPlayViewState.UpNextViewState>(expectMostRecentItem()!!.endAction).id,
        )
      }
  }

  @Test
  fun `book 2 of 3 ends and the player shows up next with book 3`() = scope.runTest {
    val second = book(series = "Saga", part = "2")
    val third = book(name = "Interference", series = "Saga", part = "3").notStarted()
    val bookFlow = MutableStateFlow(second)
    val viewModel = viewModel(book = second, bookFlow = bookFlow, library = listOf(second, third))

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        assertEquals(expected = null, actual = awaitItem())
        assertNull(awaitItem()!!.endAction)

        bookFlow.value = second.completed()
        runCurrent()

        assertEquals(
          expected =
            BookPlayViewState.UpNextViewState(
              id = third.id,
              title = "Interference",
              series = "Saga 3",
              cover = null,
              unavailable = false,
            ),
          actual = expectMostRecentItem()!!.endAction,
        )
      }
  }

  @Test
  fun `pausing in the last seconds does not offer the next book`() = scope.runTest {
    val book = book(series = "Saga", part = "2")
    val second = book.update { it.copy(positionInChapter = book.currentChapter.duration - 3_000) }
    val third = book(series = "Saga", part = "3").notStarted()
    val playStateFlow =
      MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Playing(second.id))
    val viewModel =
      viewModel(book = second, playStateFlow = playStateFlow, library = listOf(second, third))

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        runCurrent()
        assertNull(expectMostRecentItem()!!.endAction)

        playStateFlow.value = PlayStateManager.PlayState.Paused
        runCurrent()

        assertNull(expectMostRecentItem()!!.endAction)
      }
  }

  @Test
  fun `a tap on up next starts book 3 and the player shows it`() = scope.runTest {
    val second = book(series = "Saga", part = "2").completed()
    val third = book(series = "Saga", part = "3").notStarted()
    val navigator = mockk<Navigator>(relaxUnitFun = true)
    val viewModel =
      viewModel(
        book = second,
        library = listOf(second, third),
        navigator = navigator,
      )

    viewModel.onUpNextClick(third.id)
    runCurrent()

    verifyOrder {
      player.playBook(third.id)
      navigator.goTo(Destination.Playback(third.id))
      navigator.remove(Destination.Playback(second.id))
    }
  }

  @Test
  fun `book 3 in progress, book 2 ends, up next is book 3 at its place`() = scope.runTest {
    val second = book(series = "Saga", part = "2").completed()
    val third = book(series = "Saga", part = "3")
    val viewModel =
      viewModel(
        book = second,
        library = listOf(second, third),
        navigator = mockk(relaxUnitFun = true),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        runCurrent()
        assertEquals(
          expected = third.id,
          actual =
            assertIs<BookPlayViewState.UpNextViewState>(expectMostRecentItem()!!.endAction).id,
        )
      }
    viewModel.onUpNextClick(third.id)
    runCurrent()

    verify(exactly = 1) { player.playBook(third.id) }
    verify(exactly = 0) { player.setPosition(any(), any(), any(), any()) }
  }

  @Test
  fun `another book plays, completed book 2 opened, a tap on up next starts book 3`() =
    scope.runTest {
      val other = BookId("other")
      val second = book(series = "Saga", part = "2").completed()
      val third = book(series = "Saga", part = "3").notStarted()
      val viewModel =
        viewModel(
          book = second,
          playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(other)),
          library = listOf(second, third),
          navigator = mockk(relaxUnitFun = true),
        )
      backgroundScope
        .launchStartedMolecule {
          viewModel.viewState()
        }
        .test {
          runCurrent()
          assertEquals(
            expected = third.id,
            actual =
              assertIs<BookPlayViewState.UpNextViewState>(expectMostRecentItem()!!.endAction).id,
          )
        }

      viewModel.onUpNextClick(third.id)
      runCurrent()

      verifyOrder {
        player.openBook(second.id)
        player.playBook(third.id)
      }
      verify(exactly = 0) { player.playBook(second.id) }
    }

  @Test
  fun `book 3 plays, completed book 2 opened, no up next`() = scope.runTest {
    val second = book(series = "Saga", part = "2").completed()
    val third = book(series = "Saga", part = "3").notStarted()
    val viewModel =
      viewModel(
        book = second,
        playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(third.id)),
        library = listOf(second, third),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        runCurrent()
        assertNull(expectMostRecentItem()!!.endAction)
      }
  }

  @Test
  fun `book 3 is on the server, not downloaded, and the server can't be reached, up next shows it as not available`() =
    scope.runTest {
      val second = book(series = "Saga", part = "2").completed()
      val third = book(series = "Saga", part = "3").notStarted()
      val viewModel =
        viewModel(
          book = second,
          library = listOf(second, third),
          unavailableBooks = setOf(third.id),
        )

      backgroundScope
        .launchStartedMolecule {
          viewModel.viewState()
        }
        .test {
          runCurrent()
          assertEquals(
            expected = true,
            actual =
              assertIs<BookPlayViewState.UpNextViewState>(expectMostRecentItem()!!.endAction)
                .unavailable,
          )
        }
    }

  private fun viewModel(
    book: Book = this.book,
    kioskMode: Boolean = false,
    audioSeries: MutableStateFlow<Boolean> = MutableStateFlow(false),
    livePlaybackFlow: MutableStateFlow<LivePlaybackState?> = MutableStateFlow(null),
    playStateFlow: MutableStateFlow<PlayStateManager.PlayState> =
      MutableStateFlow(PlayStateManager.PlayState.Paused),
    lastPlaybackSpeed: Float = 1F,
    bookFlow: MutableStateFlow<Book> = MutableStateFlow(book),
    library: List<Book> = listOf(book),
    libraryFlow: Flow<List<Book>> = MutableStateFlow(library),
    navigator: Navigator = mockk(),
    unavailableBooks: Set<BookId> = emptySet(),
    playerTimes: Store<PlayerTimes> = Store(PlayerTimes()),
  ): BookPlayViewModel {
    return BookPlayViewModel(
      bookRepository =
        mockk {
          every { flow(book.id) } returns bookFlow
          every { flow() } returns libraryFlow
        },
      currentBookResolver =
        mockk {
          coEvery { book(book.id) } coAnswers
            {
              yield()
              book
            }
        },
      player =
        player.apply {
          every { livePlaybackStateFlow(book.id) } returns livePlaybackFlow
        },
      sleepTimer = sleepTimer,
      playStateManager = PlayStateManager(playStateFlow),
      navigator = navigator,
      bookmarkRepository = bookmarkRepository,
      volumeGainFormatter = VolumeGainFormatter(),
      batteryOptimization = batteryOptimization,
      sleepTimerPreferenceStore = SleepTimerPreferenceStore(sleepTimerDataStore),
      seekTimeStore = SeekTimeStore(Store(20.seconds)),
      bookId = book.id,
      audioSeriesRefresh = mockk(relaxUnitFun = true),
      freeBookLibrary = mockk { every { moreFromFeed(any()) } returns flowOf("Radio") },
      freeBooksExperiment = mockk { every { inTestGroup } returns audioSeries },
      dispatcherProvider =
        DispatcherProvider(
          main = scope.coroutineContext,
          io = Dispatchers.Unconfined,
          mainImmediate = scope.coroutineContext,
        ),
      kioskModeFeatureFlag = KioskModeFeatureFlag(MemoryFeatureFlag(kioskMode)),
      historyRecorder = historyRecorder,
      clock = clock,
      serverLibrary =
        serverLibrary.apply {
          every { this@apply.unavailableBooks } returns flowOf(unavailableBooks)
        },
      lastPlaybackSpeedStore = LastPlaybackSpeedStore(Store(lastPlaybackSpeed)),
      playerTimesStore = PlayerTimesStore(playerTimes),
      analytics = analytics,
    )
  }
}

private class TestClock : Clock {

  private var instant = Instant.parse("2026-10-07T08:00:00Z")

  fun advanceBy(duration: kotlin.time.Duration) {
    instant += duration
  }

  override fun now(): Instant = instant
}

private fun book(
  id: BookId = BookId(Uuid.random().toString()),
  name: String = "TestBook",
  lastPlayedAtMillis: Long = 0L,
  addedAtMillis: Long = 0L,
  series: String? = null,
  part: String? = null,
): Book {
  val chapters =
    listOf(
      chapter(),
      chapter(),
    )
  return Book(
    content =
      BookContent(
        positionInChapter = 2.5.minutes.inWholeMilliseconds,
        status = BookCategory.CURRENT,
        playbackSpeed = 1F,
        addedAt = Instant.fromEpochMilliseconds(addedAtMillis),
        chapters = chapters.map { it.id },
        currentChapter = chapters[1].id,
        isActive = true,
        lastPlayedAt = Instant.fromEpochMilliseconds(lastPlayedAtMillis),
        skipSilence = false,
        id = id,
        gain = 0F,
        metadata =
          BookMetadata(
            name = name,
            author = Uuid.random().toString(),
            album = null,
            title = null,
            genre = null,
            narrator = null,
            series = series,
            part = part,
            cover = null,
            fileLastModified = null,
          ),
      ),
    chapters = chapters,
    custom = CustomMetadata(id),
  )
}

private fun Book.completed(): Book = update {
  it.copy(
    status = BookCategory.FINISHED,
    currentChapter = chapters.last().id,
    positionInChapter = chapters.last().duration,
  )
}

private fun Book.notStarted(): Book = update {
  it.copy(
    status = BookCategory.NOT_STARTED,
    currentChapter = chapters.first().id,
    positionInChapter = 0,
  )
}

private fun chapter(): Chapter {
  return Chapter(
    id = ChapterId("http://${Uuid.random()}"),
    duration = 5.minutes.inWholeMilliseconds,
    fileLastModified = Instant.fromEpochMilliseconds(0),
    markData =
      listOf(
        MarkData(startMs = 0L, name = "Chapter Start"),
        MarkData(startMs = 2.minutes.inWholeMilliseconds, name = "Middle Section"),
        MarkData(startMs = 4.minutes.inWholeMilliseconds, name = " "),
      ),
    name = "name",
    fileSize = 0,
  )
}
