package voice.core.settings

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileAnalyticsConsentSetting internal constructor(factory: SettingFactory) :
  AnalyticsConsentSetting(
    factory.boolean("analyticsConsent", defaultValue = false),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileAutoRewindSetting internal constructor(factory: SettingFactory) :
  AutoRewindSetting(
    factory.seconds("autoRewind", 2.seconds, "AUTO_REWIND"),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileCoverColorsSetting internal constructor(factory: SettingFactory) :
  CoverColorsSetting(
    factory.boolean("coverColors", defaultValue = true),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileDeveloperMenuUnlockedSetting internal constructor(factory: SettingFactory) :
  DeveloperMenuUnlockedSetting(
    factory.boolean("developerMenuUnlocked", defaultValue = false),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileFadeOutSetting internal constructor(factory: SettingFactory) :
  FadeOutSetting(
    factory.create(
      fileName = "fadeOut",
      defaultValue = 10.seconds,
      serializer = Duration.serializer(),
    ),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileFreeBookLanguageSetting internal constructor(factory: SettingFactory) :
  FreeBookLanguageSetting(
    factory.create(
      serializer = FreeBookLanguage.serializer(),
      defaultValue = FreeBookLanguage.of(Locale.getDefault()),
      fileName = "freeBookLanguage",
    ),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileGridModeSetting internal constructor(factory: SettingFactory) :
  GridModeSetting(
    factory.fromLegacyString(
      serializer = GridMode.serializer(),
      defaultValue = GridMode.FOLLOW_DEVICE,
      fileName = "gridMode",
      legacyKey = "gridView",
    ) {
      when (it) {
        "LIST" -> GridMode.LIST
        "GRID" -> GridMode.GRID
        else -> GridMode.FOLLOW_DEVICE
      }
    },
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileHiddenSourcesSetting internal constructor(factory: SettingFactory) :
  HiddenSourcesSetting(
    factory.create(
      serializer = SetSerializer(LibrarySource.serializer()),
      defaultValue = emptySet(),
      fileName = "hiddenLibrarySources",
    ),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileHistoryTabOpenSetting internal constructor(factory: SettingFactory) :
  HistoryTabOpenSetting(
    factory.boolean("historyTabOpen", defaultValue = true),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileLastPlaybackSpeedSetting internal constructor(factory: SettingFactory) :
  LastPlaybackSpeedSetting(
    factory.create(
      serializer = Float.serializer(),
      defaultValue = 1F,
      fileName = "lastPlaybackSpeed",
    ),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileLibraryGroupingSetting internal constructor(factory: SettingFactory) :
  LibraryGroupingSetting(
    factory.create(
      serializer = LibraryGrouping.serializer(),
      defaultValue = LibraryGrouping.Series,
      fileName = "libraryGrouping",
    ),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileLockScreenSliderSetting internal constructor(factory: SettingFactory) :
  LockScreenSliderSetting(
    factory.boolean("lockScreenSlider", defaultValue = true),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FilePlayerTimesSetting internal constructor(factory: SettingFactory) :
  PlayerTimesSetting(
    factory.create(
      serializer = PlayerTimes.serializer(),
      defaultValue = PlayerTimes(),
      fileName = "playerTimes",
    ),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FilePureBlackSetting internal constructor(factory: SettingFactory) :
  PureBlackSetting(
    factory.boolean("pureBlack", defaultValue = false),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileSeekTimeSetting internal constructor(factory: SettingFactory) :
  SeekTimeSetting(
    factory.seconds("seekTime", 20.seconds, "SEEK_TIME"),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileShowHiddenBooksSetting internal constructor(factory: SettingFactory) :
  ShowHiddenBooksSetting(
    factory.boolean("showHiddenBooks", defaultValue = false),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileShowNotDownloadedBooksSetting internal constructor(factory: SettingFactory) :
  ShowNotDownloadedBooksSetting(
    factory.boolean("showNotDownloadedBooks", defaultValue = true),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileSleepTimerPreferenceSetting internal constructor(factory: SettingFactory) :
  SleepTimerPreferenceSetting(
    factory.create(
      serializer = SleepTimerPreference.serializer(),
      fileName = "sleepTime3",
      defaultValue = SleepTimerPreference.Default,
    ),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileThemeColorSchemeSetting internal constructor(factory: SettingFactory) :
  ThemeColorSchemeSetting(
    factory.create(
      serializer = ThemeColorScheme.serializer(),
      fileName = "themeColorScheme",
      defaultValue = ThemeColorScheme.VoiceBlue,
    ),
  )

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class FileThemeModeSetting internal constructor(factory: SettingFactory) :
  ThemeModeSetting(
    factory.fromLegacyBoolean(
      serializer = ThemeMode.serializer(),
      fileName = "themeMode",
      defaultValue = ThemeMode.FollowSystem,
      legacyKey = "darkTheme",
    ) {
      if (it) ThemeMode.Dark else ThemeMode.Light
    },
  )
