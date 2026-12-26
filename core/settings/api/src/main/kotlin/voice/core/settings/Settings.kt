package voice.core.settings

import kotlin.time.Duration

open class AnalyticsConsentSetting(setting: Setting<Boolean>) : Setting<Boolean> by setting

open class AutoRewindSetting(setting: Setting<Duration>) : Setting<Duration> by setting

open class CoverColorsSetting(setting: Setting<Boolean>) : Setting<Boolean> by setting

open class DeveloperMenuUnlockedSetting(setting: Setting<Boolean>) : Setting<Boolean> by setting

open class FadeOutSetting(setting: Setting<Duration>) : Setting<Duration> by setting

open class FreeBookLanguageSetting(setting: Setting<FreeBookLanguage>) :
  Setting<FreeBookLanguage> by setting

open class GridModeSetting(setting: Setting<GridMode>) : Setting<GridMode> by setting

open class HiddenSourcesSetting(setting: Setting<Set<LibrarySource>>) :
  Setting<Set<LibrarySource>> by setting

open class HistoryTabOpenSetting(setting: Setting<Boolean>) : Setting<Boolean> by setting

open class LastPlaybackSpeedSetting(setting: Setting<Float>) : Setting<Float> by setting

open class LibraryGroupingSetting(setting: Setting<LibraryGrouping>) :
  Setting<LibraryGrouping> by setting

open class LockScreenSliderSetting(setting: Setting<Boolean>) : Setting<Boolean> by setting

open class PlayerTimesSetting(setting: Setting<PlayerTimes>) : Setting<PlayerTimes> by setting

open class PureBlackSetting(setting: Setting<Boolean>) : Setting<Boolean> by setting

open class SeekTimeSetting(setting: Setting<Duration>) : Setting<Duration> by setting

open class ShowHiddenBooksSetting(setting: Setting<Boolean>) : Setting<Boolean> by setting

open class ShowNotDownloadedBooksSetting(setting: Setting<Boolean>) : Setting<Boolean> by setting

open class SleepTimerPreferenceSetting(setting: Setting<SleepTimerPreference>) :
  Setting<SleepTimerPreference> by setting

open class ThemeColorSchemeSetting(setting: Setting<ThemeColorScheme>) :
  Setting<ThemeColorScheme> by setting

open class ThemeModeSetting(setting: Setting<ThemeMode>) : Setting<ThemeMode> by setting
