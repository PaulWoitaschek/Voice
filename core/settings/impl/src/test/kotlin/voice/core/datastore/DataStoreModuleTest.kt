package voice.core.datastore

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.createGraphFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.featureflag.ExperimentUserProperties
import voice.core.initializer.AppInitializer
import voice.core.remoteconfig.api.LoadRemoteConfigOnAppStart
import voice.core.settings.AnalyticsConsentSetting
import voice.core.settings.AutoRewindSetting
import voice.core.settings.CoverColorsSetting
import voice.core.settings.LockScreenSliderSetting
import voice.core.settings.PureBlackSetting
import voice.core.settings.SeekTimeSetting
import voice.core.settings.Setting
import voice.core.settings.SleepTimerPreference
import voice.core.settings.SleepTimerPreferenceSetting
import voice.core.settings.ThemeMode
import voice.core.settings.ThemeModeSetting

@SingleIn(AppScope::class)
@DependencyGraph(
  scope = AppScope::class,
  excludes = [ExperimentUserProperties::class, LoadRemoteConfigOnAppStart::class],
)
abstract class DataStoreTestGraph {

  abstract val settings: Set<Setting<*>>
  abstract val initializers: Set<AppInitializer>
  abstract val seekTime: SeekTimeSetting
  abstract val theme: ThemeModeSetting
  abstract val preferences: PreferencesStore
  abstract val consent: AnalyticsConsentSetting

  val probe = lazy { Setting(true) }

  @Provides @IntoSet fun startupProbe(): Setting<*> = probe.value

  @Provides fun json(): Json = Json.Default

  @Provides fun context(application: Application): Context = application

  @DependencyGraph.Factory
  fun interface Factory {
    fun create(@Provides scope: CoroutineScope): DataStoreTestGraph
  }

  @Provides
  val application: Application
    get() = ApplicationProvider.getApplicationContext()
}

@RunWith(AndroidJUnit4::class)
class DataStoreModuleTest {

  @Test
  fun `startup loads the shared settings and migrates an older skip interval`() = runTest {
    val application = ApplicationProvider.getApplicationContext<Application>()
    application
      .getSharedPreferences("${application.packageName}_preferences", Context.MODE_PRIVATE)
      .edit { putInt("SEEK_TIME", 15) }

    val graph = createGraphFactory<DataStoreTestGraph.Factory>().create(backgroundScope)
    graph.initializers.single().onAppStart(application)

    assertTrue(graph.probe.isInitialized())
    val settings = graph.settings - graph.probe.value
    assertEquals(21, settings.size)
    assertEquals(15.seconds, graph.seekTime.await())
    assertEquals(ThemeMode.FollowSystem, graph.theme.await())
    assertSame(graph.seekTime, settings.single { it is SeekTimeSetting })
    assertSame(graph.theme, settings.single { it is ThemeModeSetting })
    assertSame(graph.consent, settings.single { it is AnalyticsConsentSetting })
    assertTrue(graph.preferences.downloadOverMobileData in settings)
    settings.forEach {
      val _ = it.await()
    }
    assertEquals(false, graph.consent.value)
    assertEquals(2.seconds, settings.filterIsInstance<AutoRewindSetting>().single().value)
    assertEquals(true, settings.filterIsInstance<LockScreenSliderSetting>().single().value)
    assertEquals(true, settings.filterIsInstance<CoverColorsSetting>().single().value)
    assertEquals(false, settings.filterIsInstance<PureBlackSetting>().single().value)
    assertEquals(
      SleepTimerPreference.Default,
      settings.filterIsInstance<SleepTimerPreferenceSetting>().single().value,
    )
  }
}
