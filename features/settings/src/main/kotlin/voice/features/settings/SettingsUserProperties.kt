package voice.features.settings

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import voice.core.analytics.api.Analytics
import voice.core.initializer.AppInitializer
import voice.core.settings.AutoRewindSetting
import voice.core.settings.CoverColorsSetting
import voice.core.settings.GridMode
import voice.core.settings.GridModeSetting
import voice.core.settings.LockScreenSliderSetting
import voice.core.settings.PureBlackSetting
import voice.core.settings.SeekTimeSetting
import voice.core.settings.Setting
import voice.core.settings.SleepTimerPreferenceSetting
import voice.core.settings.ThemeColorScheme
import voice.core.settings.ThemeColorSchemeSetting
import voice.core.settings.ThemeMode
import voice.core.settings.ThemeModeSetting

@ContributesIntoSet(AppScope::class)
@Inject
class SettingsUserProperties(
  private val analytics: Analytics,
  private val scope: CoroutineScope,
  private val themeModeSetting: ThemeModeSetting,
  private val pureBlackSetting: PureBlackSetting,
  private val themeColorSchemeSetting: ThemeColorSchemeSetting,
  private val coverColorsSetting: CoverColorsSetting,
  private val seekTimeSetting: SeekTimeSetting,
  private val autoRewindSetting: AutoRewindSetting,
  private val lockScreenSliderSetting: LockScreenSliderSetting,
  private val sleepTimerPreferenceSetting: SleepTimerPreferenceSetting,
  private val gridModeSetting: GridModeSetting,
) : AppInitializer {

  override fun onAppStart(application: Application) {
    report("theme", themeModeSetting) {
      when (it) {
        ThemeMode.FollowSystem -> "follow_system"
        ThemeMode.Light -> "light"
        ThemeMode.Dark -> "dark"
      }
    }
    report("pure_black", pureBlackSetting) { it.onOff() }
    report("color_scheme", themeColorSchemeSetting) {
      when (it) {
        ThemeColorScheme.VoiceBlue -> "voice_blue"
        ThemeColorScheme.Dynamic -> "dynamic"
        ThemeColorScheme.Lagoon -> "lagoon"
        ThemeColorScheme.Forest -> "forest"
        ThemeColorScheme.Sunset -> "sunset"
        ThemeColorScheme.Berry -> "berry"
        ThemeColorScheme.Lavender -> "lavender"
      }
    }
    report("cover_colors", coverColorsSetting) { it.onOff() }
    report("skip_amount", seekTimeSetting) { it.inWholeSeconds.toString() }
    report("auto_rewind", autoRewindSetting) { it.inWholeSeconds.toString() }
    report("lock_screen_slider", lockScreenSliderSetting) { it.onOff() }
    report("auto_sleep_timer", sleepTimerPreferenceSetting) { it.autoSleepTimerEnabled.onOff() }
    report("library_layout", gridModeSetting) {
      when (it) {
        GridMode.FOLLOW_DEVICE -> "follow_device"
        GridMode.LIST -> "list"
        GridMode.GRID -> "grid"
      }
    }
  }

  private fun <T : Any> report(
    name: String,
    setting: Setting<T>,
    value: (T) -> String,
  ) {
    scope.launch {
      setting.flow.filterNotNull().map(value).distinctUntilChanged().collect {
        analytics.setUserProperty(name, it)
      }
    }
  }
}

private fun Boolean.onOff(): String = if (this) "on" else "off"
