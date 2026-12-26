package voice.core.settings

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import voice.core.initializer.AppInitializer

@Inject
@ContributesIntoSet(AppScope::class)
class SettingsInitializer(private val settings: Lazy<Set<Setting<*>>>) : AppInitializer {
  override fun onAppStart(application: Application) {
    val _ = settings.value
  }
}
