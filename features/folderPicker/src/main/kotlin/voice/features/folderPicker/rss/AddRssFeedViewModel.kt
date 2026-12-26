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
import voice.core.data.BookId
import voice.core.data.rssFeedId
import voice.core.freebooks.RssAdditions
import voice.core.freebooks.RssCatalog
import voice.core.freebooks.RssChanges
import voice.core.freebooks.RssChoice
import voice.core.freebooks.RssLibrary
import voice.core.freebooks.RssPreview
import voice.core.freebooks.RssSource
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@AssistedInject
class AddRssFeedViewModel(
  private val library: RssLibrary,
  private val navigator: Navigator,
  dispatcherProvider: DispatcherProvider,
  @Assisted private val destination: Destination.AddRssFeed,
  private val additions: RssAdditions,
) {
  private val scope = MainScope(dispatcherProvider)
  internal val appendTo: BookId?
    get() = destination.appendTo?.takeIf { catalog?.books?.containsKey(it) == true }

  internal var link by mutableStateOf("")
    private set

  internal var result by mutableStateOf<RssPreview?>(null)
    private set

  internal var busy by mutableStateOf(false)
    private set

  internal var catalog by mutableStateOf<RssCatalog?>(null)
    private set

  internal var sources by mutableStateOf(emptyList<RssSource>())
    private set

  internal var enteringLink by mutableStateOf(!destination.sources && destination.sourceId == null)
    private set

  internal var replacing by mutableStateOf(false)
    private set

  internal enum class Message {
    SaveFailed,
    RefreshFailed,
    Saved,
  }

  internal var message by mutableStateOf<Message?>(null)
    private set

  internal var changes by mutableStateOf<RssChanges?>(null)
    private set

  init {
    when {
      destination.sourceId != null -> openSource(requireNotNull(destination.sourceId))
      destination.sources ->
        run {
          sources = library.sources()
          enteringLink = sources.isEmpty()
        }
    }
  }

  private fun run(action: suspend () -> Unit) {
    if (busy) return
    clearMessage()
    busy = true
    scope.launch {
      try {
        action()
      } finally {
        busy = false
      }
    }
  }

  internal fun clearMessage() {
    message = null
    changes = null
  }

  internal fun addSource() {
    edit("")
    enteringLink = true
  }

  internal fun openSource(id: String) = run {
    catalog = library.catalog(id)
    if (catalog == null) {
      enteringLink = true
      result = RssPreview.Unavailable
    }
  }

  internal fun edit(value: String) {
    link = value
    result = null
  }

  internal fun submit() {
    if (busy || link.isBlank()) return
    val existing = result as? RssPreview.Existing
    if (existing != null) {
      openBook(existing.id)
      return
    }
    run {
      val preview = library.preview(link.trim())
      val id = (preview as? RssPreview.Existing)?.id?.rssFeedId
      when {
        replacing ->
          result = if (preview is RssPreview.Existing) RssPreview.InvalidLink else preview
        id != null -> {
          catalog = library.catalog(id)
          if (catalog == null) result = RssPreview.Unavailable
        }
        preview is RssPreview.Ready -> catalog = RssCatalog(preview.feed)
        else -> result = preview
      }
    }
  }

  internal fun openBook(id: BookId) = run {
    if (catalog?.hidden?.contains(id) == true) library.show(id)
    navigator.goTo(Destination.Playback(id))
  }

  internal fun refresh() {
    val id = catalog?.sourceId ?: return
    run {
      changes = library.refresh(id)
      if (changes == null) message = Message.RefreshFailed else reload(id)
    }
  }

  private suspend fun reload(id: String) {
    catalog = library.catalog(id) ?: catalog
    if (sources.isNotEmpty()) sources = library.sources()
  }

  internal fun replaceLink() {
    edit("")
    replacing = true
  }

  internal fun confirmReplacement() {
    val feed = (result as? RssPreview.Ready)?.feed ?: return
    val id = catalog?.sourceId ?: return
    run {
      if (library.replace(id, feed)) {
        reload(id)
        edit("")
        replacing = false
      } else result = RssPreview.Unavailable
    }
  }

  internal fun save(choice: RssChoice) {
    val preview = catalog ?: return
    run {
      val ids = library.save(preview, choice)
      if (ids.isEmpty()) {
        message = Message.SaveFailed
      } else if (preview.sourceId != null && choice.episodes.all { it.url in preview.owners }) {
        catalog = library.catalog(requireNotNull(preview.sourceId)) ?: preview
        message = Message.Saved
      } else {
        additions.added(ids.first(), choice.scope?.series?.takeIf { ids.size > 1 })
        when (destination.origin) {
          Origin.Default -> navigator.setRoot(Destination.BookOverview)
          Origin.Onboarding -> navigator.goTo(Destination.OnboardingCompletion)
        }
      }
    }
  }

  internal fun back() {
    if (busy) return
    clearMessage()
    when {
      replacing && result is RssPreview.Ready -> result = null
      replacing && catalog != null -> {
        replacing = false
        edit("")
      }
      catalog != null && destination.sourceId == null -> catalog = null
      enteringLink && sources.isNotEmpty() -> enteringLink = false
      else -> navigator.goBack()
    }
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
