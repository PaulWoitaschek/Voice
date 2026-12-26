package voice.core.datastore

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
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
import voice.core.settings.SeekTimeSetting
import voice.core.settings.Setting
import voice.core.settings.ThemeMode
import voice.core.settings.ThemeModeSetting

@SingleIn(AppScope::class)
@DependencyGraph(
  scope = AppScope::class,
  excludes = [ExperimentUserProperties::class, LoadRemoteConfigOnAppStart::class],
)
interface DataStoreTestGraph {

  val settings: Set<Setting<*>>
  val initializers: Set<AppInitializer>
  val seekTime: SeekTimeSetting
  val theme: ThemeModeSetting
  val preferences: PreferencesStore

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

    assertEquals(15.seconds, graph.seekTime.await())
    assertEquals(ThemeMode.FollowSystem, graph.theme.await())
    assertSame(graph.seekTime, graph.settings.single { it is SeekTimeSetting })
    assertSame(graph.theme, graph.settings.single { it is ThemeModeSetting })
    assertTrue(graph.preferences.downloadOverMobileData in graph.settings)
    graph.settings.forEach {
      val _ = it.await()
    }
  }
}
