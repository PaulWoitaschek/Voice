package voice.features.widget

import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.store.CurrentBookStore
import voice.core.playback.playstate.PlayStateManager
import voice.core.settings.CoverColorsSetting
import voice.core.settings.LastPlaybackSpeedSetting
import voice.core.settings.Setting
import voice.core.settings.ThemeColorScheme
import voice.core.settings.ThemeColorSchemeSetting
import voice.core.sleeptimer.SleepTimerState

class WidgetDataTest {

  private val scope = TestScope()
  private val bookId = BookId("book")
  private val chapter = chapter(duration = 600_000)
  private val currentBook = MutableStateFlow<Book?>(null)
  private val playState =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)

  private val tenSecondsBeforeTheEnd = 589_999L
  private val theEnd = 599_999L

  @Test
  fun `the widget waits for the saved cover colors and follows changes`() = scope.runTest {
    val colors = MutableStateFlow<Boolean?>(null)
    val setting = mockk<Setting<Boolean>> { every { flow } returns colors }
    currentBook.value = book(positionInChapter = tenSecondsBeforeTheEnd)

    widgetData(coverColors = setting).nowPlaying.test {
      runCurrent()
      expectNoEvents()
      colors.value = true
      assertTrue(awaitItem().colorSettings.coverColors)
      colors.value = false
      assertFalse(awaitItem().colorSettings.coverColors)
    }
  }

  @Test
  fun `paused, the position moves to the end, the widget shows finished`() = scope.runTest {
    currentBook.value = book(positionInChapter = tenSecondsBeforeTheEnd)

    widgetData().nowPlaying.test {
      assertFalse(awaitItem().book!!.finished)

      currentBook.value = book(positionInChapter = theEnd)

      assertTrue(awaitItem().book!!.finished)
    }
  }

  @Test
  fun `at the end, skip back, the widget no longer shows finished`() = scope.runTest {
    currentBook.value = book(positionInChapter = theEnd)

    widgetData().nowPlaying.test {
      assertTrue(awaitItem().book!!.finished)

      currentBook.value = book(positionInChapter = tenSecondsBeforeTheEnd)

      assertFalse(awaitItem().book!!.finished)
    }
  }

  @Test
  fun `playing to the end, the widget shows finished only once playback stops`() = scope.runTest {
    currentBook.value = book(positionInChapter = tenSecondsBeforeTheEnd)
    playState.value = PlayStateManager.PlayState.Playing(bookId)

    widgetData().nowPlaying.test {
      assertFalse(awaitItem().book!!.finished)

      currentBook.value = book(positionInChapter = theEnd)
      assertFalse(awaitItem().book!!.finished)

      playState.value = PlayStateManager.PlayState.Paused
      assertTrue(awaitItem().book!!.finished)
    }
  }

  private fun book(positionInChapter: Long): Book =
    book(chapters = listOf(chapter), positionInChapter = positionInChapter, id = bookId).update {
      if (positionInChapter == theEnd) it.copy(status = BookCategory.FINISHED) else it
    }

  private fun TestScope.widgetData(coverColors: Setting<Boolean> = Setting(false)) =
    WidgetData(
      bookRepository = mockk { every { flow(bookId) } returns currentBook },
      bookContentRepo = mockk(relaxed = true),
      customMetadataRepo = mockk(relaxed = true),
      currentBookResolver = lazy { mockk { coEvery { book(bookId) } returns null } },
      currentBookStore =
        MemoryStore<BookId?>(bookId).let { CurrentBookStore(it.data, it::updateData) { true } },
      lastPlaybackSpeedSetting = LastPlaybackSpeedSetting(Setting(1F)),
      playStateManager = PlayStateManager(playState),
      sleepTimer = mockk { every { state } returns MutableStateFlow(SleepTimerState.Disabled) },
      themeColorSchemeSetting = ThemeColorSchemeSetting(Setting(ThemeColorScheme.entries.first())),
      coverColorsSetting = CoverColorsSetting(coverColors),
      coverSeedColors = mockk(),
      images = mockk(),
      scope = backgroundScope,
    )
}
