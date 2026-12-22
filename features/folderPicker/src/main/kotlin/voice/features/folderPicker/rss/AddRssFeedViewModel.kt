package voice.features.folderPicker.rss

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesTo
import kotlinx.coroutines.launch
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.freebooks.RssLayout
import voice.core.freebooks.RssLibrary
import voice.core.freebooks.RssPreview
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@AssistedInject
class AddRssFeedViewModel(
  private val library: RssLibrary,
  private val navigator: Navigator,
  dispatcherProvider: DispatcherProvider,
  @Assisted private val destination: Destination.AddRssFeed,
) {

  private val scope = MainScope(dispatcherProvider)
  internal val replacing = destination.replace != null
  internal var link by mutableStateOf("")
    private set

  internal var result by mutableStateOf<RssPreview?>(null)
    private set

  internal var busy by mutableStateOf(false)
    private set

  internal fun edit(value: String) {
    link = value
    result = null
  }

  internal fun submit() {
    if (busy || link.isBlank()) return
    val existing = result as? RssPreview.Existing
    if (existing != null) {
      navigator.goTo(Destination.Playback(existing.id))
      return
    }
    busy = true
    scope.launch {
      result = library.preview(link.trim())
      busy = false
    }
  }

  internal fun save(layout: RssLayout) {
    val feed = (result as? RssPreview.Ready)?.feed ?: return
    if (busy) return
    busy = true
    scope.launch {
      val replace = destination.replace
      if (replace != null) {
        if (library.replace(replace, feed)) navigator.goBack() else result = RssPreview.Unavailable
      } else if (library.add(feed, layout) != null) {
        when (destination.origin) {
          Origin.Default -> navigator.setRoot(Destination.BookOverview)
          Origin.Onboarding -> navigator.goTo(Destination.OnboardingCompletion)
        }
      } else result = RssPreview.Unavailable
      busy = false
    }
  }

  internal fun back() {
    if (result is RssPreview.Ready) {
      if (!busy) result = null
    } else navigator.goBack()
  }

  @AssistedFactory
  interface Factory {
    fun create(destination: Destination.AddRssFeed): AddRssFeedViewModel

    @ContributesTo(AppScope::class)
    interface Provider {
      val rssViewModelFactory: Factory
    }
  }
}
