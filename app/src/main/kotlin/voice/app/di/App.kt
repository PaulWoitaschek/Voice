package voice.app.di

import android.app.Application
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.createGraphFactory
import voice.core.common.rootGraph
import voice.core.initializer.AppInitializer
import voice.core.settings.Setting

class App : Application() {

  // perf: Inject all preferences at startup so their reads run in parallel before the first screen.
  @Inject lateinit var settings: Set<Setting<*>>
  @Inject lateinit var appInitializers: Set<AppInitializer>

  override fun onCreate() {
    super.onCreate()

    rootGraph =
      createGraphFactory<AppGraph.Factory>().create(this).also { graph ->
        graph.inject(this)
      }

    appInitializers.forEach {
      it.onAppStart(this)
    }
  }
}
