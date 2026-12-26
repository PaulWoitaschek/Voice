package voice.features.settings

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.analytics.api.Analytics
import voice.core.playback.AutoRewindAmountStore
import voice.core.playback.LockScreenSliderStore
import voice.core.playback.SeekTimeStore
import voice.core.settings.Setting
import voice.core.settings.SettingFactory
import voice.core.sleeptimer.SleepTimerPreference
import voice.core.sleeptimer.SleepTimerPreferenceStore
import voice.core.ui.CoverColorsStore
import voice.core.ui.GridMode
import voice.core.ui.GridModeStore
import voice.core.ui.PureBlackStore
import voice.core.ui.ThemeColorScheme
import voice.core.ui.ThemeColorSchemeStore
import voice.core.ui.ThemeMode
import voice.core.ui.ThemeModeStore

@RunWith(AndroidJUnit4::class)
class SettingsUserPropertiesTest {

  private val scope = TestScope()
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val pureBlackStore = Setting(false)
  private val sleepTimerPreferenceStore = Setting(SleepTimerPreference.Default)

  private val autoRewind = Setting(2.seconds)

  private fun TestScope.startTheApp(
    themeMode: Setting<ThemeMode> = Setting(ThemeMode.FollowSystem),
    pureBlack: Setting<Boolean> = pureBlackStore,
    themeColorScheme: Setting<ThemeColorScheme> = Setting(ThemeColorScheme.VoiceBlue),
    coverColors: Setting<Boolean> = Setting(true),
    seekTimeStore: Setting<Duration> = Setting(20.seconds),
    autoRewindAmountStore: Setting<Duration> = autoRewind,
    lockScreenSlider: Setting<Boolean> = Setting(true),
    sleepTimerPreference: Setting<SleepTimerPreference> = sleepTimerPreferenceStore,
    gridMode: Setting<GridMode> = Setting(GridMode.FOLLOW_DEVICE),
  ) {
    SettingsUserProperties(
        analytics = analytics,
        scope = backgroundScope,
        themeModeStore = ThemeModeStore(themeMode),
        pureBlackStore = PureBlackStore(pureBlack),
        themeColorSchemeStore = ThemeColorSchemeStore(themeColorScheme),
        coverColorsStore = CoverColorsStore(coverColors),
        seekTimeStore = SeekTimeStore(seekTimeStore),
        autoRewindAmountStore = AutoRewindAmountStore(autoRewindAmountStore),
        lockScreenSliderStore = LockScreenSliderStore(lockScreenSlider),
        sleepTimerPreferenceStore = SleepTimerPreferenceStore(sleepTimerPreference),
        gridModeStore = GridModeStore(gridMode),
      )
      .onAppStart(ApplicationProvider.getApplicationContext())
    runCurrent()
  }

  private suspend fun <T : Any> defaultOf(setting: Setting<T>): Setting<T> =
    Setting(setting.await())

  @Test
  fun `never opened settings, start the app, settings reported with their defaults`() =
    scope.runTest {
      val application: Application = ApplicationProvider.getApplicationContext()
      val sharedPreferences = application.getSharedPreferences("prefs", Context.MODE_PRIVATE)
      val factory =
        SettingFactory(backgroundScope, application, lazyOf(sharedPreferences), Json.Default)

      startTheApp(
        themeMode = defaultOf(ThemeModeStore(factory)),
        pureBlack = defaultOf(PureBlackStore(factory)),
        themeColorScheme = defaultOf(ThemeColorSchemeStore(factory)),
        coverColors = defaultOf(CoverColorsStore(factory)),
        seekTimeStore = defaultOf(SeekTimeStore(factory)),
        autoRewindAmountStore = defaultOf(AutoRewindAmountStore(factory)),
        lockScreenSlider = defaultOf(LockScreenSliderStore(factory)),
        sleepTimerPreference = defaultOf(SleepTimerPreferenceStore(factory)),
        gridMode = defaultOf(GridModeStore(factory)),
      )

      verify(exactly = 1) {
        analytics.setUserProperty("theme", "follow_system")
        analytics.setUserProperty("pure_black", "off")
        analytics.setUserProperty("color_scheme", "voice_blue")
        analytics.setUserProperty("cover_colors", "on")
        analytics.setUserProperty("skip_amount", "20")
        analytics.setUserProperty("auto_rewind", "2")
        analytics.setUserProperty("lock_screen_slider", "on")
        analytics.setUserProperty("auto_sleep_timer", "off")
        analytics.setUserProperty("library_layout", "follow_device")
      }
      verify(exactly = 9) { analytics.setUserProperty(any(), any()) }
    }

  @Test
  fun `the app waits for the saved theme before reporting it`() = scope.runTest {
    val theme = MutableStateFlow<ThemeMode?>(null)
    startTheApp(themeMode = mockk { every { flow } returns theme })
    verify(exactly = 0) { analytics.setUserProperty("theme", any()) }

    theme.value = ThemeMode.Dark
    runCurrent()

    assertEquals(listOf("dark"), reported("theme"))
  }

  @Test
  fun `settings, turn on pure black, pure black reported as on`() = scope.runTest {
    startTheApp()

    pureBlackStore.value = true
    runCurrent()

    verify(exactly = 1) { analytics.setUserProperty("pure_black", "on") }
  }

  @Test
  fun `settings, change auto rewind to off, auto rewind reported as off`() = scope.runTest {
    startTheApp()

    autoRewind.value = 0.seconds
    runCurrent()

    verify(exactly = 1) { analytics.setUserProperty("auto_rewind", "0") }
  }

  @Test
  fun `settings, turn on the automatic sleep timer, automatic sleep timer reported as on, without its times`() =
    scope.runTest {
      startTheApp()

      sleepTimerPreferenceStore.value =
        sleepTimerPreferenceStore.value.copy(autoSleepTimerEnabled = true)
      runCurrent()
      val current = sleepTimerPreferenceStore.value
      sleepTimerPreferenceStore.value =
        current.copy(
          autoSleepStartTime = current.autoSleepStartTime.plusHours(1),
          autoSleepDuration = 30.minutes,
        )
      runCurrent()

      verify(exactly = 1) { analytics.setUserProperty("auto_sleep_timer", "on") }
      verify(exactly = 10) { analytics.setUserProperty(any(), any()) }
    }

  private fun reported(name: String): List<String> {
    val values = mutableListOf<String>()
    verify { analytics.setUserProperty(name, capture(values)) }
    return values
  }

  @Test
  fun `the theme reports follow system, light and dark`() = scope.runTest {
    val themeMode = Setting(ThemeMode.FollowSystem)
    startTheApp(themeMode = themeMode)

    themeMode.value = ThemeMode.Light
    runCurrent()
    themeMode.value = ThemeMode.Dark
    runCurrent()

    assertEquals(expected = listOf("follow_system", "light", "dark"), actual = reported("theme"))
  }

  @Test
  fun `the color scheme reports each scheme`() = scope.runTest {
    val themeColorScheme = Setting(ThemeColorScheme.VoiceBlue)
    startTheApp(themeColorScheme = themeColorScheme)

    listOf(
        ThemeColorScheme.Dynamic,
        ThemeColorScheme.Berry,
        ThemeColorScheme.Forest,
        ThemeColorScheme.Lagoon,
        ThemeColorScheme.Lavender,
        ThemeColorScheme.Sunset,
      )
      .forEach { scheme ->
        themeColorScheme.value = scheme
        runCurrent()
      }

    assertEquals(
      expected = listOf("voice_blue", "dynamic", "berry", "forest", "lagoon", "lavender", "sunset"),
      actual = reported("color_scheme"),
    )
  }

  @Test
  fun `the library layout reports follow device, list and grid`() = scope.runTest {
    val gridMode = Setting(GridMode.FOLLOW_DEVICE)
    startTheApp(gridMode = gridMode)

    gridMode.value = GridMode.LIST
    runCurrent()
    gridMode.value = GridMode.GRID
    runCurrent()

    assertEquals(
      expected = listOf("follow_device", "list", "grid"),
      actual = reported("library_layout"),
    )
  }

  @Test
  fun `pure black, cover colors, lock screen slider and automatic sleep timer report off and on`() =
    scope.runTest {
      val coverColors = Setting(false)
      val lockScreenSlider = Setting(false)
      startTheApp(coverColors = coverColors, lockScreenSlider = lockScreenSlider)

      pureBlackStore.value = true
      coverColors.value = true
      lockScreenSlider.value = true
      sleepTimerPreferenceStore.value =
        sleepTimerPreferenceStore.value.copy(autoSleepTimerEnabled = true)
      runCurrent()

      listOf("pure_black", "cover_colors", "lock_screen_slider", "auto_sleep_timer").forEach {
        assertEquals(expected = listOf("off", "on"), actual = reported(it))
      }
    }
}
