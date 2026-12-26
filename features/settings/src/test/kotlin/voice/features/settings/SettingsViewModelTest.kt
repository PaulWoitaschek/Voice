package voice.features.settings

import android.net.Uri
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import app.cash.turbine.test
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.ServerAccount
import voice.core.common.AppInfoProvider
import voice.core.common.DispatcherProvider
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.DocumentFileWithUri
import voice.core.data.folders.FolderType
import voice.core.data.supporter.SupporterBadge
import voice.core.data.supporter.SupporterStatus
import voice.core.data.supporter.SupporterStatusStore
import voice.core.documentfile.CachedDocumentFile
import voice.core.featureflag.MemoryFeatureFlag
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
import voice.core.settings.Setting
import voice.core.settings.SleepTimerPreference
import voice.core.settings.SleepTimerPreferenceSetting
import voice.core.settings.ThemeColorScheme
import voice.core.settings.ThemeColorSchemeSetting
import voice.core.settings.ThemeMode
import voice.core.settings.ThemeModeSetting
import voice.core.ui.DynamicColorAvailability
import voice.core.ui.GridCount
import voice.navigation.Destination
import voice.navigation.Navigator

class SettingsViewModelTest {

  private val scope = TestScope()
  private val themeModeSetting = Setting(ThemeMode.FollowSystem)
  private val themeColorSchemeSetting = Setting(ThemeColorScheme.VoiceBlue)
  private val pureBlackSetting = Setting(false)
  private val coverColorsSetting = Setting(true)
  private val autoRewindSetting = Setting(10.seconds)
  private val seekTimeSetting = spyk(Setting(30.seconds))

  private val lockScreenSliderSetting = Setting(true)
  private val gridModeSetting = Setting(GridMode.GRID)
  private val sleepTimerPreferenceSetting = Setting(SleepTimerPreference.Default)
  private val analyticsConsentSetting = Setting(false)
  private val developerMenuUnlockedSetting = Setting(false)
  private val navigator =
    mockk<Navigator> {
      every { goTo(any()) } just Runs
    }
  private val appInfoProvider =
    mockk<AppInfoProvider> {
      every { versionName } returns "1.2.3"
      every { analyticsIncluded } returns true
      every { installTime } returns Instant.parse("2026-06-01T00:00:00Z")
    }
  private val gridCount =
    mockk<GridCount> {
      every { useGridAsDefault() } returns true
    }
  private val kioskModeFeatureFlag = MemoryFeatureFlag(false)
  private val serverName = MutableStateFlow<String?>(null)
  private val serverAccount =
    mockk<ServerAccount>(relaxUnitFun = true) {
      every { serverName } returns this@SettingsViewModelTest.serverName
    }
  private val supporterStatusStore = MemoryStore(SupporterStatus())
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val dynamicColorAvailability =
    mockk<DynamicColorAvailability> {
      every { isSupported() } returns true
    }
  private val audiobookFolders =
    mockk<AudiobookFolders> {
      every { all() } returns flowOf(emptyMap())
      every { withoutAccess() } returns flowOf(emptyMap())
    }

  private val viewModel =
    SettingsViewModel(
      themeModeSetting = ThemeModeSetting(themeModeSetting),
      themeColorSchemeSetting = ThemeColorSchemeSetting(themeColorSchemeSetting),
      pureBlackSetting = PureBlackSetting(pureBlackSetting),
      coverColorsSetting = CoverColorsSetting(coverColorsSetting),
      seekTimeSetting = SeekTimeSetting(seekTimeSetting),
      autoRewindSetting = AutoRewindSetting(autoRewindSetting),
      lockScreenSliderSetting = LockScreenSliderSetting(lockScreenSliderSetting),
      navigator = navigator,
      appInfoProvider = appInfoProvider,
      gridModeSetting = GridModeSetting(gridModeSetting),
      sleepTimerPreferenceSetting = SleepTimerPreferenceSetting(sleepTimerPreferenceSetting),
      analyticsConsentSetting = AnalyticsConsentSetting(analyticsConsentSetting),
      gridCount = gridCount,
      kioskModeFeatureFlag = KioskModeFeatureFlag(kioskModeFeatureFlag),
      developerMenuUnlockedSetting = DeveloperMenuUnlockedSetting(developerMenuUnlockedSetting),
      dynamicColorAvailability = dynamicColorAvailability,
      audiobookFolders = audiobookFolders,
      supporterStatusStore =
        SupporterStatusStore(supporterStatusStore.data, supporterStatusStore::updateData),
      zone = { ZoneOffset.UTC },
      dispatcherProvider =
        DispatcherProvider(scope.coroutineContext, scope.coroutineContext, scope.coroutineContext),
      serverAccount = serverAccount,
      analytics = analytics,
    )

  @Test
  fun `view state defaults to follow system and voice blue`() = scope.runTest {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        awaitItem().let {
          assertEquals(expected = ThemeMode.FollowSystem, actual = it.themeMode)
          assertEquals(expected = ThemeColorScheme.VoiceBlue, actual = it.themeColorScheme)
        }
      }
  }

  @Test
  fun `theme mode changes update view state`() = scope.runTest {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertEquals(expected = ThemeMode.FollowSystem, actual = awaitItem().themeMode)

        viewModel.setThemeMode(ThemeMode.Dark)
        assertEquals(expected = ThemeMode.Dark, actual = awaitItem().themeMode)

        viewModel.setThemeMode(ThemeMode.Light)
        assertEquals(expected = ThemeMode.Light, actual = awaitItem().themeMode)

        viewModel.setThemeMode(ThemeMode.FollowSystem)
        assertEquals(expected = ThemeMode.FollowSystem, actual = awaitItem().themeMode)
      }
  }

  @Test
  fun `dynamic color is offered when supported`() = scope.runTest {
    every { dynamicColorAvailability.isSupported() } returns true

    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertEquals(expected = true, actual = awaitItem().dynamicColorAvailable)
      }
  }

  @Test
  fun `dynamic color is not offered when unsupported`() = scope.runTest {
    every { dynamicColorAvailability.isSupported() } returns false

    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertEquals(expected = false, actual = awaitItem().dynamicColorAvailable)
      }
  }

  @Test
  fun `selecting dynamic color updates view state`() = scope.runTest {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertEquals(expected = ThemeColorScheme.VoiceBlue, actual = awaitItem().themeColorScheme)

        viewModel.setThemeColorScheme(ThemeColorScheme.Dynamic)

        assertEquals(expected = ThemeColorScheme.Dynamic, actual = awaitItem().themeColorScheme)
      }
  }

  @Test
  fun `developer menu is hidden until app version tapped 13 times`() = scope.runTest {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertEquals(expected = false, actual = awaitItem().showDeveloperMenu)

        repeat(13) {
          viewModel.onAppVersionClick()
        }

        assertEquals(expected = true, actual = awaitItem().showDeveloperMenu)
      }
  }

  @Test
  fun `developer menu unlock emits snackbar effect`() = scope.runTest {
    viewModel.viewEffects.test {
      repeat(13) {
        viewModel.onAppVersionClick()
      }

      assertIs<SettingsViewEffect.DeveloperMenuUnlocked>(awaitItem())
    }
  }

  @Test
  fun `openDeveloperMenu navigates to developer settings`() {
    viewModel.openDeveloperMenu()

    verify(exactly = 1) {
      navigator.goTo(Destination.DeveloperSettings)
    }
  }

  @Test
  fun `settings, with analytics on, tap the support card, the support screen is reported as opened from the settings`() {
    viewModel.openSupportVoice()

    verify(exactly = 1) {
      navigator.goTo(Destination.SupportVoice)
      analytics.event("support_open", mapOf("from" to "settings"))
    }
  }

  @Test
  fun `openFolderPicker navigates to folder picker`() {
    viewModel.openFolderPicker()

    verify(exactly = 1) {
      navigator.goTo(Destination.FolderPicker)
    }
  }

  @Test
  fun `view state shows the supporter badge`() = scope.runTest {
    supporterStatusStore.updateData {
      SupporterStatus(
        supporterSince = Instant.parse("2025-11-02T00:00:00Z").toEpochMilliseconds(),
        subscribedMonths = 12,
      )
    }

    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        awaitItem().let {
          assertEquals(expected = SupporterBadge.OneYear, actual = it.supporterBadge)
          assertEquals(expected = YearMonth.of(2025, 11), actual = it.supporterSince)
        }
      }
  }

  @Test
  fun `view state has no badge without support`() = scope.runTest {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertNull(awaitItem().supporterBadge)
      }
  }

  @Test
  fun `view state lists the audiobook folder names alphabetically`() = scope.runTest {
    every { audiobookFolders.all() } returns
      flowOf(
        mapOf(
          FolderType.Root to listOf(folder("Sci-Fi")),
          FolderType.SingleFolder to listOf(folder("crime"), folder("Audiobooks")),
        ),
      )

    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        runCurrent()
        assertEquals(
          expected = listOf("Audiobooks", "crime", "Sci-Fi"),
          actual = expectMostRecentItem().folderNames,
        )
      }
  }

  @Test
  fun `view state tells about folders without access`() = scope.runTest {
    every { audiobookFolders.withoutAccess() } returns
      flowOf(mapOf(FolderType.Root to listOf(mockk<Uri>())))

    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        runCurrent()
        assertEquals(expected = true, actual = expectMostRecentItem().foldersWithoutAccess)
      }
  }

  @Test
  fun `kiosk mode shows sample folder names`() = scope.runTest {
    kioskModeFeatureFlag.value = true

    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        runCurrent()
        assertEquals(
          expected = KioskModeDemoData.folderNames,
          actual = expectMostRecentItem().folderNames,
        )
      }
  }

  @Test
  fun `setUseGrid stores the layout immediately`() {
    viewModel.setUseGrid(false)
    assertEquals(expected = GridMode.LIST, actual = gridModeSetting.value)

    viewModel.setUseGrid(true)
    assertEquals(expected = GridMode.GRID, actual = gridModeSetting.value)
  }

  @Test
  fun `quick changes to the automatic sleep timer keep both times and the enabled state`() {
    val start = LocalTime.of(23, 0)
    val end = LocalTime.of(7, 0)
    viewModel.setAutoSleepTimer(true)
    viewModel.setAutoSleepTimerStart(start)
    viewModel.setAutoSleepTimerEnd(end)

    assertEquals(
      SleepTimerPreference.Default.copy(
        autoSleepTimerEnabled = true,
        autoSleepStartTime = start,
        autoSleepEndTime = end,
      ),
      sleepTimerPreferenceSetting.value,
    )
  }

  @Test
  fun `follow device layout resolves through the grid count`() = scope.runTest {
    gridModeSetting.value = GridMode.FOLLOW_DEVICE
    every { gridCount.useGridAsDefault() } returns false

    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        runCurrent()
        assertEquals(expected = false, actual = expectMostRecentItem().useGrid)
      }
  }

  @Test
  fun `skip amount stays within its range`() = scope.runTest {
    viewModel.seekAmountChanged(15.seconds)
    assertEquals(expected = 15.seconds, actual = seekTimeSetting.value)

    viewModel.seekAmountChanged(1.seconds)
    assertEquals(expected = 3.seconds, actual = seekTimeSetting.value)

    viewModel.seekAmountChanged(90.seconds)
    assertEquals(expected = 60.seconds, actual = seekTimeSetting.value)
  }

  @Test
  fun `view state is loading until every setting is read`() = scope.runTest {
    every { audiobookFolders.all() } returns
      flow {
        delay(1.seconds)
        emit(emptyMap())
      }

    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .test {
        runCurrent()
        assertNull(expectMostRecentItem())

        advanceTimeBy(1.seconds)
        runCurrent()
        assertNotNull(expectMostRecentItem())
      }
  }

  @Test
  fun `settings show both saved intervals on the first frame`() {
    val interval = MutableStateFlow<Duration?>(null)
    every { seekTimeSetting.flow } returns interval
    scope.runTest {
      backgroundScope
        .launchMolecule(RecompositionMode.Immediate) { viewModel.viewState() }
        .test {
          assertNull(awaitItem())
          runCurrent()
          expectNoEvents()
          interval.value = 17.seconds
          val state = assertNotNull(awaitItem())
          assertEquals(17.seconds, state.seekTime)
          assertEquals(10.seconds, state.autoRewind)
          interval.value = 18.seconds
          assertEquals(18.seconds, awaitItem()!!.seekTime)
        }
    }
  }

  @Test
  fun `quick steps of the skip amount add up and stay within its range`() = scope.runTest {
    viewModel.seekAmountStepped(1.seconds)
    viewModel.seekAmountStepped(1.seconds)
    assertEquals(expected = 32.seconds, actual = seekTimeSetting.value)

    seekTimeSetting.value = 59.seconds
    viewModel.seekAmountStepped(1.seconds)
    viewModel.seekAmountStepped(1.seconds)
    assertEquals(expected = 60.seconds, actual = seekTimeSetting.value)
  }

  @Test
  fun `quick steps of auto rewind add up and stay within its range`() = scope.runTest {
    viewModel.autoRewindAmountStepped(-1.seconds)
    viewModel.autoRewindAmountStepped(-1.seconds)
    assertEquals(expected = 8.seconds, actual = autoRewindSetting.value)

    autoRewindSetting.value = 1.seconds
    viewModel.autoRewindAmountStepped(-1.seconds)
    viewModel.autoRewindAmountStepped(-1.seconds)
    assertEquals(expected = 0.seconds, actual = autoRewindSetting.value)
  }

  @Test
  fun `auto rewind stays within its range`() = scope.runTest {
    viewModel.autoRewindAmountChanged(0.seconds)
    assertEquals(expected = 0.seconds, actual = autoRewindSetting.value)

    viewModel.autoRewindAmountChanged(-1.seconds)
    assertEquals(expected = 0.seconds, actual = autoRewindSetting.value)

    viewModel.autoRewindAmountChanged(25.seconds)
    assertEquals(expected = 20.seconds, actual = autoRewindSetting.value)
  }

  @Test
  fun `the lock screen slider can be turned off and on again`() = scope.runTest {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertTrue(awaitItem().lockScreenSlider)

        viewModel.toggleLockScreenSlider()
        assertFalse(awaitItem().lockScreenSlider)
        assertFalse(lockScreenSliderSetting.value)

        viewModel.toggleLockScreenSlider()
        assertTrue(awaitItem().lockScreenSlider)
      }
  }

  @Test
  fun `pure black can be turned on and off again`() = scope.runTest {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertFalse(awaitItem().pureBlack)

        viewModel.togglePureBlack()
        assertTrue(awaitItem().pureBlack)
        assertTrue(pureBlackSetting.value)

        viewModel.togglePureBlack()
        assertFalse(awaitItem().pureBlack)
      }
  }

  @Test
  fun `cover colors can be turned off and on again`() = scope.runTest {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .filterNotNull()
      .test {
        assertTrue(awaitItem().coverColors)

        viewModel.toggleCoverColors()
        assertFalse(awaitItem().coverColors)
        assertFalse(coverColorsSetting.value)

        viewModel.toggleCoverColors()
        assertTrue(awaitItem().coverColors)
      }
  }
}

private fun folder(name: String) =
  DocumentFileWithUri(
    documentFile =
      mockk<CachedDocumentFile> {
        every { this@mockk.name } returns name
        every { isFile } returns false
      },
    uri = mockk(),
  )
