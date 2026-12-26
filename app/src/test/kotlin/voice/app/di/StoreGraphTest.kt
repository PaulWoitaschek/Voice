package voice.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.createGraph
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import voice.app.BuildConfig
import voice.core.playback.AutoRewindAmountStore
import voice.core.playback.SeekTimeStore
import voice.core.store.Store

@Suppress("SUSPICIOUS_UNUSED_MULTIBINDING")
@SingleIn(AppScope::class)
@DependencyGraph(scope = AppScope::class)
internal interface StoreTestGraph {
  @Provides
  val application: Application
    get() = ApplicationProvider.getApplicationContext()

  val stores: Set<Store<*>>
  val skip: SeekTimeStore
  val rewind: AutoRewindAmountStore
}

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class StoreGraphTest {
  @Test
  fun `startup includes all stores and shares the player intervals`() {
    val graph = createGraph<StoreTestGraph>()
    val stores = graph.stores
    assertEquals(if (BuildConfig.FLAVOR == "play") 43 else 42, stores.size)
    assertSame(graph.skip, stores.single { it is SeekTimeStore })
    assertSame(graph.rewind, stores.single { it is AutoRewindAmountStore })
  }
}
