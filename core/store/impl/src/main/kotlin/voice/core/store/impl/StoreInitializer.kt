package voice.core.store.impl

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import voice.core.initializer.AppInitializer
import voice.core.logging.api.Logger
import voice.core.store.Store

@Inject
@ContributesIntoSet(AppScope::class)
class StoreInitializer(
  private val scope: CoroutineScope,
  private val stores: Set<Store<*>>,
) : AppInitializer {
  override fun onAppStart(application: Application) {
    stores.forEach { store ->
      scope.launch {
        try {
          val _ = store.data.first()
        } catch (e: Exception) {
          if (e is CancellationException) throw e
          Logger.w(e, "Could not preload store")
        }
      }
    }
  }
}
