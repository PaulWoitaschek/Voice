package voice.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import dev.zacsweers.metro.Inject
import java.time.Instant
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.ServerAccount
import voice.core.common.AppInfoProvider
import voice.core.common.DispatcherProvider
import voice.core.common.FeedbackLinks
import voice.core.common.MainScope
import voice.core.data.folders.AudiobookFolders
import voice.core.data.supporter.SupporterStatusStore
import voice.core.documentfile.nameWithoutExtension
import voice.core.kioskmode.KioskModeDemoData
import voice.core.kioskmode.KioskModeFeatureFlag
import voice.core.settings.AnalyticsConsentSetting
import voice.core.settings.AutoRewindSetting
import voice.core.settings.CoverColorsSetting
import voice.core.settings.DeveloperMenuUnlockedSetting
import voice.core.settings.GridMode
import voice.core.settings.GridModeSetting
import voice.core.settings.LockScreenSliderSetting
import voice.core.settings.PureBlackSetting
import voice.core.settings.SeekTimeSetting
import voice.core.settings.SleepTimerPreferenceSetting
import voice.core.settings.ThemeColorScheme
import voice.core.settings.ThemeColorSchemeSetting
import voice.core.settings.ThemeMode
import voice.core.settings.ThemeModeSetting
import voice.core.ui.DynamicColorAvailability
import voice.core.ui.GridCount
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@Inject
class SettingsViewModel(
  private val themeModeSetting: ThemeModeSetting,
  private val themeColorSchemeSetting: ThemeColorSchemeSetting,
  private val pureBlackSetting: PureBlackSetting,
  private val coverColorsSetting: CoverColorsSetting,
  private val seekTimeSetting: SeekTimeSetting,
  private val autoRewindSetting: AutoRewindSetting,
  private val lockScreenSliderSetting: LockScreenSliderSetting,
  private val navigator: Navigator,
  private val appInfoProvider: AppInfoProvider,
  private val gridModeSetting: GridModeSetting,
  private val sleepTimerPreferenceSetting: SleepTimerPreferenceSetting,
  private val analyticsConsentSetting: AnalyticsConsentSetting,
  private val gridCount: GridCount,
  private val kioskModeFeatureFlag: KioskModeFeatureFlag,
  private val developerMenuUnlockedSetting: DeveloperMenuUnlockedSetting,
  private val dynamicColorAvailability: DynamicColorAvailability,
  private val audiobookFolders: AudiobookFolders,
  private val supporterStatusStore: SupporterStatusStore,
  private val zone: () -> ZoneId,
  private val dispatcherProvider: DispatcherProvider,
  private val serverAccount: ServerAccount,
  private val analytics: Analytics,
) : SettingsListener {

  private val mainScope = MainScope(dispatcherProvider)
  internal val viewEffects: SharedFlow<SettingsViewEffect>
    field = MutableSharedFlow<SettingsViewEffect>(extraBufferCapacity = 1)
  private var appVersionTapCount = 0

  /**
   * ux: Null until every setting is read. Placeholder values would show for a moment and then
   * animate over to the real ones, as if they had just been changed.
   */
  @Composable
  fun viewState(): SettingsViewState? {
    val themeMode = themeModeSetting.flow.collectAsState().value
    val themeColorScheme = themeColorSchemeSetting.flow.collectAsState().value
    val pureBlack = pureBlackSetting.flow.collectAsState().value
    val coverColors = coverColorsSetting.flow.collectAsState().value
    val seekTime = seekTimeSetting.flow.collectAsState().value
    val autoRewind = autoRewindSetting.flow.collectAsState().value
    val lockScreenSlider = lockScreenSliderSetting.flow.collectAsState().value
    val gridMode = gridModeSetting.flow.collectAsState().value
    val autoSleepTimer = sleepTimerPreferenceSetting.flow.collectAsState().value
    val analyticsEnabled = analyticsConsentSetting.flow.collectAsState().value
    // perf: reading the folders and their names asks other processes, so that's kept off the main
    // thread
    val folderNames = remember {
      folderNames()
    }
      .collectAsState(initial = null, context = dispatcherProvider.io)
      .value
    val foldersWithoutAccess = remember {
      foldersWithoutAccess()
    }
      .collectAsState(initial = null, context = dispatcherProvider.io)
      .value
    val showDeveloperMenu = developerMenuUnlockedSetting.flow.collectAsState().value
    val supporterStatus = remember {
      supporterStatusStore.data
    }
      .collectAsState(initial = null)
      .value
    val audiobookshelfServer = remember {
      serverAccount.serverName.map(::AudiobookshelfServerName)
    }
      .collectAsState(initial = null)
      .value
    val dynamicColorAvailable = remember {
      dynamicColorAvailability.isSupported()
    }
    if (
      themeMode == null ||
        themeColorScheme == null ||
        pureBlack == null ||
        coverColors == null ||
        seekTime == null ||
        autoRewind == null ||
        lockScreenSlider == null ||
        gridMode == null ||
        autoSleepTimer == null ||
        analyticsEnabled == null ||
        folderNames == null ||
        foldersWithoutAccess == null ||
        showDeveloperMenu == null ||
        supporterStatus == null ||
        audiobookshelfServer == null
    ) {
      return null
    }
    return SettingsViewState(
      themeMode = themeMode,
      themeColorScheme = themeColorScheme,
      pureBlack = pureBlack,
      coverColors = coverColors,
      dynamicColorAvailable = dynamicColorAvailable,
      seekTime = seekTime,
      autoRewind = autoRewind,
      lockScreenSlider = lockScreenSlider,
      appVersion = appInfoProvider.versionName,
      useGrid =
        when (gridMode) {
          GridMode.LIST -> false
          GridMode.GRID -> true
          GridMode.FOLLOW_DEVICE -> gridCount.useGridAsDefault()
        },
      autoSleepTimer =
        SettingsViewState.AutoSleepTimerViewState(
          enabled = autoSleepTimer.autoSleepTimerEnabled,
          startTime = autoSleepTimer.autoSleepStartTime,
          endTime = autoSleepTimer.autoSleepEndTime,
        ),
      analyticsEnabled = analyticsEnabled,
      showAnalyticSetting = appInfoProvider.analyticsIncluded,
      showDeveloperMenu = showDeveloperMenu,
      supporterBadge = supporterStatus.badge,
      supporterSince =
        supporterStatus.supporterSince?.let {
          YearMonth.from(Instant.ofEpochMilli(it).atZone(zone()))
        },
      folderNames = folderNames,
      foldersWithoutAccess = foldersWithoutAccess,
      audiobookshelfServer = audiobookshelfServer.name,
    )
  }

  /** ux: Tells a server that is still loading apart from no server at all. */
  private data class AudiobookshelfServerName(val name: String?)

  private fun folderNames(): Flow<List<String>> {
    if (kioskModeFeatureFlag.get()) {
      return flowOf(KioskModeDemoData.folderNames)
    }
    return audiobookFolders.all().map { folders ->
      folders.values
        .flatten()
        .map { it.documentFile.nameWithoutExtension() }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }
  }

  private fun foldersWithoutAccess(): Flow<Boolean> {
    if (kioskModeFeatureFlag.get()) {
      return flowOf(false)
    }
    return audiobookFolders.withoutAccess().map { folders ->
      folders.values.any { it.isNotEmpty() }
    }
  }

  override fun close() {
    navigator.goBack()
  }

  override fun setThemeMode(themeMode: ThemeMode) {
    themeModeSetting.value = themeMode
  }

  override fun setThemeColorScheme(themeColorScheme: ThemeColorScheme) {
    themeColorSchemeSetting.value = themeColorScheme
  }

  override fun togglePureBlack() {
    pureBlackSetting.value = !pureBlackSetting.value
  }

  override fun toggleCoverColors() {
    coverColorsSetting.value = !coverColorsSetting.value
  }

  override fun setUseGrid(useGrid: Boolean) {
    gridModeSetting.value = if (useGrid) GridMode.GRID else GridMode.LIST
  }

  override fun seekAmountChanged(amount: Duration) {
    seekTimeSetting.value = amount.coerceIn(SEEK_TIME_RANGE)
  }

  override fun seekAmountStepped(step: Duration) {
    seekAmountChanged(seekTimeSetting.value + step)
  }

  override fun autoRewindAmountChanged(amount: Duration) {
    autoRewindSetting.value = amount.coerceIn(AUTO_REWIND_RANGE)
  }

  override fun autoRewindAmountStepped(step: Duration) {
    autoRewindAmountChanged(autoRewindSetting.value + step)
  }

  override fun toggleLockScreenSlider() {
    lockScreenSliderSetting.value = !lockScreenSliderSetting.value
  }

  override fun getSupport() {
    navigator.goTo(Destination.Website(FeedbackLinks.QUESTIONS))
  }

  override fun suggestIdea() {
    navigator.goTo(Destination.Website(FeedbackLinks.IDEAS))
  }

  override fun openBugReport() {
    navigator.goTo(Destination.Website(FeedbackLinks.bugReport(appInfoProvider.versionName)))
  }

  override fun openFaq() {
    navigator.goTo(Destination.Website(FeedbackLinks.FAQ))
  }

  override fun openSupportVoice() {
    analytics.event("support_open", mapOf("from" to "settings"))
    navigator.goTo(Destination.SupportVoice)
  }

  override fun openFolderPicker() {
    navigator.goTo(Destination.FolderPicker)
  }

  override fun openAudiobookshelf() {
    mainScope.launch {
      navigator.goTo(
        if (serverAccount.isConnected()) {
          Destination.AudiobookshelfSettings
        } else {
          Destination.AudiobookshelfLogin(Origin.Default)
        },
      )
    }
  }

  override fun setAutoSleepTimer(checked: Boolean) {
    sleepTimerPreferenceSetting.value =
      sleepTimerPreferenceSetting.value.copy(autoSleepTimerEnabled = checked)
  }

  override fun setAutoSleepTimerStart(time: LocalTime) {
    sleepTimerPreferenceSetting.value =
      sleepTimerPreferenceSetting.value.copy(autoSleepStartTime = time)
  }

  override fun setAutoSleepTimerEnd(time: LocalTime) {
    sleepTimerPreferenceSetting.value =
      sleepTimerPreferenceSetting.value.copy(autoSleepEndTime = time)
  }

  override fun toggleAnalytics() {
    analyticsConsentSetting.value = !analyticsConsentSetting.value
  }

  override fun onAppVersionClick() {
    if (developerMenuUnlockedSetting.value) {
      return
    }
    if (++appVersionTapCount >= 13) {
      developerMenuUnlockedSetting.value = true
      viewEffects.tryEmit(SettingsViewEffect.DeveloperMenuUnlocked)
    }
  }

  override fun openDeveloperMenu() {
    navigator.goTo(Destination.DeveloperSettings)
  }
}

internal val SEEK_TIME_RANGE = 3.seconds..60.seconds
internal val AUTO_REWIND_RANGE = 0.seconds..20.seconds
