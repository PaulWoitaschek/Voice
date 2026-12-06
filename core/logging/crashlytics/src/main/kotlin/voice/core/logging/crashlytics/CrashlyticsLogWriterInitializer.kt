package voice.core.logging.crashlytics

import android.app.ActivityManager
import android.app.Application
import androidx.core.content.getSystemService
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import voice.core.initializer.AppInitializer
import voice.core.logging.api.Logger

@ContributesIntoSet(AppScope::class)
class CrashlyticsLogWriterInitializer : AppInitializer {

  private val scope = CoroutineScope(Dispatchers.IO)

  override fun onAppStart(application: Application) {
    Logger.install(CrashlyticsLogWriter())
    scope.launch {
      // Crashlytics reports an ANR without its reason, and a log line only uploads with a later
      // event.
      application.getSystemService<ActivityManager>()?.let(::lastAnrMessage)?.let {
        Logger.nonFatal(LastAnr(it))
      }
    }
  }
}
