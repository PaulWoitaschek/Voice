package voice.features.playbackScreen

import app.cash.turbine.test
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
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
import voice.core.data.store.CurrentBookStore
import voice.core.featureflag.MemoryFeatureFlag
import voice.core.kioskmode.KioskModeDemoData
import voice.core.kioskmode.KioskModeFeatureFlag
import voice.core.playback.CurrentBookResolver
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlaybackError
import voice.core.playback.PlaybackFailure
import voice.core.playback.PlayerController
import voice.core.playback.SeekTimeStore
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.overlay
import voice.core.playback.playstate.PlayStateManager
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerMode.TimedWithDuration
import voice.core.sleeptimer.SleepTimerPreference
import voice.core.sleeptimer.SleepTimerPreferenceStore
import voice.core.sleeptimer.SleepTimerState
import voice.navigation.Destination
import voice.navigation.Navigator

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
  private val sleepTimerDataStore =
    MemoryDataStore(SleepTimerPreference.Default.copy(duration = 5.minutes))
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
              SleepTimerMode.EndOfChapter -> SleepTimerState.Enabled.WithEndOfChapter
            }
        }
      every {
        disable()
      } answers
        {
          stateFlow.value = SleepTimerState.Disabled
        }
    }

  private val player = mockk<PlayerController>()
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val playStateManager =
    mockk<PlayStateManager> {
      every { playStateFlow } returns MutableStateFlow(PlayStateManager.PlayState.Paused)
      every { playState } returns PlayStateManager.PlayState.Paused
    }
  private val currentBookStoreId = MemoryDataStore<BookId?>(book.id)
  private val currentBookResolver =
    mockk<CurrentBookResolver> {
      coEvery { book(book.id) } returns book
    }
  private val serverLibrary =
    mockk<ServerLibrary>(relaxUnitFun = true) {
      every { unavailableBooks } returns flowOf(emptySet())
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
  private val viewModel =
    BookPlayViewModel(
      bookRepository =
        mockk {
          coEvery { get(book.id) } returns book
          every { flow(book.id) } returns MutableStateFlow(book)
          every { flow() } returns MutableStateFlow(listOf(book))
        },
      currentBookResolver = currentBookResolver,
      player = player,
      sleepTimer = sleepTimer,
      playStateManager = playStateManager,
      currentBookStoreId = CurrentBookStore(currentBookStoreId),
      navigator = mockk(),
      bookmarkRepository = bookmarkRepository,
      volumeGainFormatter = mockk(),
      batteryOptimization = mockk(),
      sleepTimerPreferenceStore = SleepTimerPreferenceStore(sleepTimerDataStore),
      seekTimeStore = SeekTimeStore(MemoryDataStore(20.seconds)),
      bookId = book.id,
      audioSeriesRefresh = mockk(relaxUnitFun = true),
      dispatcherProvider =
        DispatcherProvider(scope.coroutineContext, scope.coroutineContext, scope.coroutineContext),
      kioskModeFeatureFlag = KioskModeFeatureFlag(MemoryFeatureFlag(false)),
      historyRecorder = historyRecorder,
      clock = clock,
      serverLibrary = serverLibrary,
      lastPlaybackSpeedStore = LastPlaybackSpeedStore(MemoryDataStore(1F)),
      playerTimesStore = PlayerTimesStore(MemoryDataStore(PlayerTimes())),
      analytics = analytics,
    )

  @Test
  fun `opening a server book refreshes only that book`() = scope.runTest {
    val serverBook = book(id = BookId("abs://item/book"))
    val _ = viewModel(book = serverBook, serverLibrary = serverLibrary)
    runCurrent()

    verify(exactly = 1) { serverLibrary.refreshBook(serverBook.id) }
    verify(exactly = 0) { serverLibrary.sync(any()) }
  }

  @Test
  fun `opening a local book or a free book skips Audiobookshelf`() = scope.runTest {
    val _ =
      viewModel(book = book(id = BookId("content://local/book")), serverLibrary = serverLibrary)
    val _ =
      viewModel(book = book(id = BookId("podcast://series/book")), serverLibrary = serverLibrary)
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
  fun `the open chapter list follows the book and a tap seeks to the displayed chapter`() =
    scope.runTest {
      val books = MutableStateFlow(book)
      coEvery { currentBookResolver.book(book.id) } answers { books.value }
      every { player.setPosition(any(), any(), any()) } just Runs
      val viewModel = viewModel(bookFlow = books, player = player)
      viewModel.onCurrentChapterClick()

      backgroundScope
        .launchStartedMolecule { viewModel.viewState() }
        .test {
          runCurrent()
          val choices = expectMostRecentItem()!!.chapterChoices
          assertEquals(
            listOf(
              Triple(1, "Chapter Start", "0:00"),
              Triple(2, "Middle Section", "2:00"),
              Triple(3, null, "4:00"),
              Triple(4, "Chapter Start", "5:00"),
              Triple(5, "Middle Section", "7:00"),
              Triple(6, null, "9:00"),
            ),
            choices.map { Triple(it.number, it.name, it.time) },
          )
          val first = book.chapters.first().copy(markData = listOf(MarkData(0L, "Opening")))
          books.value = book.copy(chapters = listOf(first, book.chapters.last()))
          runCurrent()

          val updated = expectMostRecentItem()!!.chapterChoices
          assertEquals("Opening", updated.first().name)
          assertEquals("Chapter Start", updated[1].name)
          viewModel.onChapterClick(choices[1])
          runCurrent()
          verify(exactly = 0) { player.setPosition(any(), any(), any()) }
          viewModel.onChapterClick(updated[1])
          runCurrent()

          verify(exactly = 1) {
            player.setPosition(0L, book.chapters.last().id, ListeningEvent.Type.ChapterChange)
          }
          assertNull(viewModel.dialogState.value)
          cancelAndIgnoreRemainingEvents()
        }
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
    val playerTimes = MemoryDataStore(PlayerTimes())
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
    val playerTimes = MemoryDataStore(PlayerTimes())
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
    val player =
      mockk<PlayerController> {
        every { setPosition(any(), any(), any()) } just Runs
      }
    val viewModel = viewModel(player = player)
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
  fun `opening a book lets another book play on`() = scope.runTest {
    val otherBook = BookId("other")
    val currentBookStore = MemoryDataStore<BookId?>(otherBook)
    val player = mockk<PlayerController>()
    val viewModel =
      viewModel(
        player = player,
        currentBookStore = currentBookStore,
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
    verify(exactly = 0) { player.pauseIfCurrentBookDifferentFrom(any()) }
    assertEquals(expected = otherBook, actual = currentBookStore.data.first())
  }

  @Test
  fun `opening a book while nothing plays makes it the current book`() = scope.runTest {
    val currentBookStore = MemoryDataStore<BookId?>(BookId("other"))
    val player = mockk<PlayerController>()

    val _ = viewModel(player = player, currentBookStore = currentBookStore)
    runCurrent()

    verify { player.pauseIfCurrentBookDifferentFrom(book.id) }
    assertEquals(expected = book.id, actual = currentBookStore.data.first())
  }

  @Test
  fun `playing the opened book stops the other book`() = scope.runTest {
    val currentBookStore = MemoryDataStore<BookId?>(BookId("other"))
    val player = mockk<PlayerController> { every { play() } just Runs }
    val viewModel =
      viewModel(
        player = player,
        currentBookStore = currentBookStore,
        playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(BookId("other"))),
      )

    viewModel.playPause()
    runCurrent()

    verifyOrder {
      player.pauseIfCurrentBookDifferentFrom(book.id)
      player.play()
    }
    assertEquals(expected = book.id, actual = currentBookStore.data.first())
  }

  @Test
  fun `skipping in the opened book stops the other book`() = scope.runTest {
    val currentBookStore = MemoryDataStore<BookId?>(BookId("other"))
    val player = mockk<PlayerController> { every { fastForward() } just Runs }
    val viewModel =
      viewModel(
        player = player,
        currentBookStore = currentBookStore,
        playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(BookId("other"))),
      )

    viewModel.fastForward()
    runCurrent()

    verifyOrder {
      player.pauseIfCurrentBookDifferentFrom(book.id)
      player.fastForward()
    }
    assertEquals(expected = book.id, actual = currentBookStore.data.first())
  }

  @Test
  fun `skipping in the current book doesn't switch books`() = scope.runTest {
    val player = mockk<PlayerController> { every { fastForward() } just Runs }
    val viewModel = viewModel(player = player)

    viewModel.fastForward()
    runCurrent()

    verify(exactly = 1) { player.fastForward() }
    verify(exactly = 0) { player.pauseIfCurrentBookDifferentFrom(any()) }
  }

  @Test
  fun `a chapter that no longer exists doesn't stop the other book`() = scope.runTest {
    val otherBook = BookId("other")
    val currentBookStore = MemoryDataStore<BookId?>(otherBook)
    val player = mockk<PlayerController>()
    val viewModel =
      viewModel(
        player = player,
        currentBookStore = currentBookStore,
        playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(BookId("other"))),
      )

    viewModel.onChapterClick(
      BookPlayViewState.ChapterChoice(99, "Removed", "0:00", ChapterId("removed"), 0L),
    )
    runCurrent()

    verify(exactly = 0) { player.pauseIfCurrentBookDifferentFrom(any()) }
    assertEquals(expected = otherBook, actual = currentBookStore.data.first())
  }

  @Test
  fun `the speed sheet only stops the other book once the speed changes`() = scope.runTest {
    val otherBook = BookId("other")
    val currentBookStore = MemoryDataStore<BookId?>(otherBook)
    val player = mockk<PlayerController> { every { setSpeed(any()) } just Runs }
    val viewModel =
      viewModel(
        player = player,
        currentBookStore = currentBookStore,
        playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(BookId("other"))),
      )

    viewModel.onPlaybackSpeedIconClick()
    runCurrent()
    verify(exactly = 0) { player.pauseIfCurrentBookDifferentFrom(any()) }
    assertEquals(expected = otherBook, actual = currentBookStore.data.first())

    viewModel.onPlaybackSpeedChanged(1.5F)
    runCurrent()
    verifyOrder {
      player.pauseIfCurrentBookDifferentFrom(book.id)
      player.setSpeed(1.5F)
    }
    assertEquals(expected = book.id, actual = currentBookStore.data.first())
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
        assertNull(awaitItem()!!.upNext)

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
          actual = expectMostRecentItem()!!.upNext,
        )
      }
  }

  @Test
  fun `book 2 plays its last seconds, up next shows once it stops`() = scope.runTest {
    val second =
      book(series = "Saga", part = "2").completed().update {
        it.copy(positionInChapter = it.positionInChapter - 3_000)
      }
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
        assertNull(expectMostRecentItem()!!.upNext)

        playStateFlow.value = PlayStateManager.PlayState.Paused
        runCurrent()

        assertEquals(expected = third.id, actual = expectMostRecentItem()!!.upNext?.id)
      }
  }

  @Test
  fun `a tap on up next starts book 3 and the player shows it`() = scope.runTest {
    val second = book(series = "Saga", part = "2").completed()
    val third = book(series = "Saga", part = "3").notStarted()
    val currentBookStore = MemoryDataStore<BookId?>(second.id)
    val player =
      mockk<PlayerController> {
        every { pauseIfCurrentBookDifferentFrom(third.id) } just Runs
        every { play() } just Runs
      }
    val navigator = mockk<Navigator>(relaxUnitFun = true)
    val viewModel =
      viewModel(
        book = second,
        player = player,
        currentBookStore = currentBookStore,
        library = listOf(second, third),
        navigator = navigator,
      )

    viewModel.onUpNextClick(third.id)
    runCurrent()

    verifyOrder {
      player.pauseIfCurrentBookDifferentFrom(third.id)
      player.play()
    }
    assertEquals(expected = third.id, actual = currentBookStore.data.first())
    verifyOrder {
      navigator.goTo(Destination.Playback(third.id))
      navigator.remove(Destination.Playback(second.id))
    }
  }

  @Test
  fun `book 3 in progress, book 2 ends, up next is book 3 at its place`() = scope.runTest {
    val second = book(series = "Saga", part = "2").completed()
    val third = book(series = "Saga", part = "3")
    val player =
      mockk<PlayerController> {
        every { pauseIfCurrentBookDifferentFrom(third.id) } just Runs
        every { play() } just Runs
      }
    val viewModel =
      viewModel(
        book = second,
        player = player,
        library = listOf(second, third),
        navigator = mockk(relaxUnitFun = true),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        runCurrent()
        assertEquals(expected = third.id, actual = expectMostRecentItem()!!.upNext?.id)
      }
    viewModel.onUpNextClick(third.id)
    runCurrent()

    verify(exactly = 1) { player.play() }
    verify(exactly = 0) { player.setPosition(any(), any(), any(), any()) }
  }

  @Test
  fun `another book plays, completed book 2 opened, a tap on up next pauses it and starts book 3`() =
    scope.runTest {
      val other = BookId("other")
      val second = book(series = "Saga", part = "2").completed()
      val third = book(series = "Saga", part = "3").notStarted()
      val currentBookStore = MemoryDataStore<BookId?>(other)
      val player =
        mockk<PlayerController> {
          every { pauseIfCurrentBookDifferentFrom(third.id) } just Runs
          every { play() } just Runs
        }
      val viewModel =
        viewModel(
          book = second,
          player = player,
          currentBookStore = currentBookStore,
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
          assertEquals(expected = third.id, actual = expectMostRecentItem()!!.upNext?.id)
        }
      assertEquals(expected = other, actual = currentBookStore.data.first())

      viewModel.onUpNextClick(third.id)
      runCurrent()

      verifyOrder {
        player.pauseIfCurrentBookDifferentFrom(third.id)
        player.play()
      }
      verify(exactly = 0) { player.pauseIfCurrentBookDifferentFrom(second.id) }
      assertEquals(expected = third.id, actual = currentBookStore.data.first())
    }

  @Test
  fun `book 3 plays, completed book 2 opened, no up next`() = scope.runTest {
    val second = book(series = "Saga", part = "2").completed()
    val third = book(series = "Saga", part = "3").notStarted()
    val viewModel =
      viewModel(
        book = second,
        currentBookStore = MemoryDataStore(third.id),
        playStateFlow = MutableStateFlow(PlayStateManager.PlayState.Playing(third.id)),
        library = listOf(second, third),
      )

    backgroundScope
      .launchStartedMolecule {
        viewModel.viewState()
      }
      .test {
        runCurrent()
        assertNull(expectMostRecentItem()!!.upNext)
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
          assertEquals(expected = true, actual = expectMostRecentItem()!!.upNext?.unavailable)
        }
    }

  private fun viewModel(
    book: Book = this.book,
    player: PlayerController? = null,
    currentBookStore: MemoryDataStore<BookId?> = MemoryDataStore(book.id),
    kioskMode: Boolean = false,
    livePlaybackFlow: MutableStateFlow<LivePlaybackState?> = MutableStateFlow(null),
    playStateFlow: MutableStateFlow<PlayStateManager.PlayState> =
      MutableStateFlow(PlayStateManager.PlayState.Paused),
    lastPlaybackSpeed: Float = 1F,
    bookFlow: MutableStateFlow<Book> = MutableStateFlow(book),
    library: List<Book> = listOf(book),
    navigator: Navigator = mockk(),
    unavailableBooks: Set<BookId> = emptySet(),
    serverLibrary: ServerLibrary = mockk {
      every { this@mockk.unavailableBooks } returns flowOf(unavailableBooks)
    },
    playerTimes: MemoryDataStore<PlayerTimes> = MemoryDataStore(PlayerTimes()),
  ): BookPlayViewModel {
    return BookPlayViewModel(
      bookRepository =
        mockk {
          coEvery { get(book.id) } returns book
          every { flow(book.id) } returns bookFlow
          every { flow() } returns MutableStateFlow(library)
        },
      currentBookResolver = currentBookResolver,
      player =
        (player ?: mockk()).apply {
          every { pauseIfCurrentBookDifferentFrom(book.id) } just Runs
          every { livePlaybackStateFlow(book.id) } returns livePlaybackFlow
        },
      sleepTimer = sleepTimer,
      playStateManager =
        mockk {
          every { this@mockk.playStateFlow } returns playStateFlow
          every { playState } returns playStateFlow.value
        },
      currentBookStoreId = CurrentBookStore(currentBookStore),
      navigator = navigator,
      bookmarkRepository = mockk(),
      volumeGainFormatter = mockk(),
      batteryOptimization = mockk { coEvery { shouldRequest() } returns false },
      sleepTimerPreferenceStore = SleepTimerPreferenceStore(sleepTimerDataStore),
      seekTimeStore = SeekTimeStore(MemoryDataStore(20.seconds)),
      bookId = book.id,
      audioSeriesRefresh = mockk(relaxUnitFun = true),
      dispatcherProvider =
        DispatcherProvider(
          main = scope.coroutineContext,
          io = Dispatchers.Unconfined,
          mainImmediate = scope.coroutineContext,
        ),
      kioskModeFeatureFlag = KioskModeFeatureFlag(MemoryFeatureFlag(kioskMode)),
      historyRecorder = historyRecorder,
      clock = clock,
      serverLibrary = serverLibrary,
      lastPlaybackSpeedStore = LastPlaybackSpeedStore(MemoryDataStore(lastPlaybackSpeed)),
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
  it.copy(currentChapter = chapters.last().id, positionInChapter = chapters.last().duration)
}

private fun Book.notStarted(): Book = update {
  it.copy(currentChapter = chapters.first().id, positionInChapter = 0)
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
