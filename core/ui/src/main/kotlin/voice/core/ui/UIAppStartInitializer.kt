package voice.core.ui

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import voice.core.initializer.AppInitializer
import voice.core.settings.ThemeMode
import voice.core.settings.ThemeModeSetting

@ContributesIntoSet(AppScope::class)
class UIAppStartInitializer(
  private val themeModeSetting: ThemeModeSetting,
  private val scope: CoroutineScope,
  private val okHttpClient: Lazy<OkHttpClient>,
  private val fetchers: Set<Fetcher.Factory<Uri>>,
) : AppInitializer {

  override fun onAppStart(application: Application) {
    SingletonImageLoader.setSafe { context ->
      ImageLoader.Builder(context)
        .components {
          fetchers.forEach { add(it, Uri::class) }
          add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient.value }))
        }
        .build()
    }
    themeModeSetting.flow
      .filterNotNull()
      .onEach { themeMode ->
        val nightMode =
          when (themeMode) {
            ThemeMode.FollowSystem -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            ThemeMode.Light -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.Dark -> AppCompatDelegate.MODE_NIGHT_YES
          }
        AppCompatDelegate.setDefaultNightMode(nightMode)
      }
      .launchIn(scope)
    // perf: after the first screen, so the settings don't compute the schemes on the main thread
    scope.launch(Dispatchers.Default) {
      delay(1.seconds)
      prepareSeedColorSchemes(application)
    }
  }
}
