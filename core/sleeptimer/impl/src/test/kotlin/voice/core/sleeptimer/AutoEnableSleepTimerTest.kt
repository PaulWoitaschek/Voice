package voice.core.sleeptimer

import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import voice.core.data.BookId
import voice.core.playback.playstate.PlayStateManager
import voice.core.settings.Setting
import voice.core.settings.SleepTimerPreference
import voice.core.settings.SleepTimerPreferenceSetting

class AutoEnableSleepTimerMinimalTest {
  private val testDispatcher = StandardTestDispatcher()
  private val testScope = TestScope(testDispatcher)
  private val sleepTimerPreferenceSetting =
    SleepTimerPreferenceSetting(Setting(SleepTimerPreference.Default))
  private val playState =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val sleepTimer =
    mockk<SleepTimer>(relaxUnitFun = true) {
      every { state } returns MutableStateFlow(SleepTimerState.Disabled)
    }

  private fun prefs(
    enabled: Boolean,
    start: LocalTime = LocalTime.of(22, 0),
    end: LocalTime = LocalTime.of(6, 0),
    duration: Duration = 30.minutes,
  ) =
    SleepTimerPreference(
      autoSleepTimerEnabled = enabled,
      autoSleepStartTime = start,
      autoSleepEndTime = end,
      duration = duration,
    )

  private val sut =
    AutoEnableSleepTimer(
      sleepTimerPreferenceSetting = sleepTimerPreferenceSetting,
      playStateManager = PlayStateManager(playState),
      sleepTimer = sleepTimer,
      clock =
        object : Clock {
          override fun now() = Instant.parse("2020-01-01T23:00:00Z")
        },
      zone = { ZoneId.of("UTC") },
      scope = testScope.backgroundScope,
    )

  @Test
  fun `enables when playing and in time window`() = testScope.runTest {
    sleepTimerPreferenceSetting.value = prefs(enabled = true)

    sut.onAppStart(mockk())
    playState.value = PlayStateManager.PlayState.Playing(BookId("book"))
    advanceUntilIdle()
    yield()

    coVerify { sleepTimer.enable(SleepTimerMode.TimedWithDefault) }
  }

  @Test
  fun `another book that plays right away doesn't enable it again`() = testScope.runTest {
    sleepTimerPreferenceSetting.value = prefs(enabled = true)

    sut.onAppStart(mockk())
    playState.value = PlayStateManager.PlayState.Playing(BookId("book"))
    advanceUntilIdle()
    yield()
    playState.value = PlayStateManager.PlayState.Playing(BookId("other"))
    advanceUntilIdle()
    yield()

    coVerify(exactly = 1) { sleepTimer.enable(any()) }
  }

  @Test
  fun `does nothing when sleeptimer is disabled`() = testScope.runTest {
    sleepTimerPreferenceSetting.value = prefs(enabled = false)

    sut.onAppStart(mockk())
    playState.value = PlayStateManager.PlayState.Playing(BookId("book"))
    advanceUntilIdle()
    yield()

    coVerify(exactly = 0) { sleepTimer.enable(any()) }
  }
}
