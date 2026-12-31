package voice.features.freeBooks

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesTo
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.BookId
import voice.core.freebooks.AudioSeriesCatalog
import voice.core.freebooks.FreeBook
import voice.core.freebooks.FreeBookDetail
import voice.core.freebooks.FreeBookLanguage
import voice.core.freebooks.FreeBookLanguageStore
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.FreeBooksExperiment
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@AssistedInject
class FreeBooksViewModel(
  private val seriesCatalog: AudioSeriesCatalog,
  private val library: FreeBookLibrary,
  private val languageStore: FreeBookLanguageStore,
  private val navigator: Navigator,
  private val analytics: Analytics,
  private val samplePlayer: SamplePlayer,
  dispatcherProvider: DispatcherProvider,
  private val experiment: FreeBooksExperiment,
  @Assisted private val destination: Destination.FreeBooks,
) {

  private val scope = MainScope(dispatcherProvider)

  val query = TextFieldState()

  private var shelf by mutableStateOf<Shelf>(Shelf.Loading)
  private var retries by mutableIntStateOf(0)

  private var sheet by mutableStateOf<Sheet?>(null)
  private var loadingDetail: Job? = null
  private var adding = false

  private var searchTracked = false

  @Composable
  internal fun viewState(): FreeBooksViewState {
    val enabled = experiment.inTestGroup.collectAsState(initial = null).value
    if (enabled == false) LaunchedEffect(Unit) { onBack() }
    val sources =
      if (enabled == true && destination.entry.withSources)
        library.savedFeeds.collectAsState(initial = null).value
      else null
    val language = remember { languageStore.data }.collectAsState(initial = null).value
    // order: a grid with only the header resets the scroll position
    if (enabled != true || language == null || (destination.entry.withSources && sources == null)) {
      return FreeBooksViewState(language = null, content = null, sheet = null, sources = null)
    }
    val inLibrary = remember { library.ids }.collectAsState(initial = emptySet()).value
    val sample = remember { samplePlayer.state }.collectAsState().value
    val search = search()
    val typing by remember { derivedStateOf { query.text.isNotBlank() } }
    val request = Request(language, search)
    val revision by seriesCatalog.revision.collectAsState()
    LaunchedEffect(Unit) { seriesCatalog.refresh() }
    LaunchedEffect(request, retries, revision) {
      load(request)
    }
    // guard: the old series stay in memory for one frame after a language or search change
    val shown = shelf.takeUnless { it is Shelf.Loaded && it.request != request } ?: Shelf.Loading
    return FreeBooksViewState(
      language = language,
      sources = sources,
      content =
        when (shown) {
          Shelf.Loading -> FreeBooksContent.Loading
          Shelf.Error -> FreeBooksContent.Error
          is Shelf.Loaded ->
            if (shown.books.isEmpty()) {
              FreeBooksContent.Empty(shown.request.search)
            } else {
              val books = shown.books.map { it.toViewState(inLibrary) }
              val picks =
                if (typing || search.isNotEmpty()) emptyMap()
                else
                  shown.books
                    .mapIndexedNotNull { index, book ->
                      book.pick?.let { Recommendation(books[index], it) }
                    }
                    .sortedBy { it.pick.position }
                    .groupBy { it.pick.section }
              FreeBooksContent.Books(books, picks)
            }
        },
      sheet =
        sheet?.let { sheet ->
          FreeBookSheetViewState(
            book = sheet.book.toViewState(inLibrary),
            detail =
              when (val detail = sheet.detail) {
                Sheet.Detail.Loading -> FreeBookSheetViewState.Detail.Loading
                Sheet.Detail.Error -> FreeBookSheetViewState.Detail.Error
                is Sheet.Detail.Loaded ->
                  FreeBookSheetViewState.Detail.Loaded(
                    chapterCount = detail.detail.chapters.size,
                    duration = detail.detail.duration,
                    description = detail.detail.description,
                    sample = sample,
                    explicit = detail.detail.explicit,
                  )
              },
          )
        },
    )
  }

  @OptIn(FlowPreview::class)
  @Composable
  private fun search(): String {
    fun typed() = query.text.toString().trim()
    return produceState(initialValue = typed()) {
        // perf: one request for a word, not one for each letter
        snapshotFlow { typed() }.debounce(SEARCH_DEBOUNCE).collect { value = it }
      }
      .value
  }

  private suspend fun load(request: Request) {
    // ux: keep the current shelf visible during a catalog update
    if ((shelf as? Shelf.Loaded)?.request != request) shelf = Shelf.Loading
    if (request.search.isNotEmpty() && !searchTracked) {
      searchTracked = true
      analytics.event("free_books_search")
    }
    val books = seriesCatalog.series(request.language, request.search)
    shelf =
      if (books == null || (books.isEmpty() && request.search.isEmpty())) {
        Shelf.Error
      } else {
        Shelf.Loaded(request, books)
      }
  }

  internal fun onRetry() {
    shelf = Shelf.Loading
    retries++
  }

  internal fun onLanguageSelect(language: FreeBookLanguage) {
    scope.launch {
      if (languageStore.data.first() == language) return@launch
      val _ = languageStore.updateData { language }
      analytics.event("free_books_language", mapOf("language" to language.code))
    }
  }

  internal fun onFeedClick(sourceId: String?) {
    if (!destination.entry.withSources) return
    scope.launch {
      if (experiment.inTestGroup.first()) {
        navigator.goTo(Destination.AddRssFeed(Origin.Default, sourceId = sourceId))
      }
    }
  }

  internal fun onBookClick(identifier: String) {
    samplePlayer.stop()
    val book = (shelf as? Shelf.Loaded)?.books?.find { it.identifier == identifier } ?: return
    sheet = Sheet(book, Sheet.Detail.Loading)
    loadDetail(book)
  }

  internal fun onDetailRetry() {
    val sheet = sheet ?: return
    this.sheet = sheet.copy(detail = Sheet.Detail.Loading)
    loadDetail(sheet.book)
  }

  private fun loadDetail(book: FreeBook) {
    loadingDetail?.cancel()
    loadingDetail = scope.launch {
      val detail = seriesCatalog.detail(book)
      sheet = Sheet(book, detail?.let(Sheet.Detail::Loaded) ?: Sheet.Detail.Error)
    }
  }

  internal fun onSheetDismiss() {
    loadingDetail?.cancel()
    samplePlayer.stop()
    sheet = null
  }

  internal fun onSampleClick() {
    val detail = (sheet?.detail as? Sheet.Detail.Loaded)?.detail ?: return
    if (samplePlayer.state.value != SampleState.Stopped) {
      samplePlayer.stop()
      return
    }
    val chapter = detail.chapters.firstOrNull() ?: return
    samplePlayer.play(chapter.url)
    analytics.event("free_book_sample", mapOf("kind" to "series"))
  }

  // platform: nothing keeps the app alive in the background while a sample plays
  internal fun onStop() {
    samplePlayer.stop()
  }

  internal fun onAdd() {
    val detail = (sheet?.detail as? Sheet.Detail.Loaded)?.detail ?: return
    // guard: a second tap would count the book twice
    if (adding) return
    adding = true
    samplePlayer.stop()
    scope.launch {
      if (detail.book.id !in library.ids.first()) {
        val _ = library.add(detail)
        analytics.event(
          "free_book_add",
          mapOf("count" to library.ids.first().size.toString(), "kind" to "series"),
        )
      }
      sheet = null
      adding = false
      when (destination.origin) {
        Origin.Default -> navigator.setRoot(Destination.BookOverview)
        Origin.Onboarding -> navigator.goTo(Destination.OnboardingCompletion)
      }
    }
  }

  internal fun onBack() {
    samplePlayer.stop()
    navigator.goBack()
  }

  @AssistedFactory
  interface Factory {
    fun create(destination: Destination.FreeBooks): FreeBooksViewModel

    @ContributesTo(AppScope::class)
    interface Provider {
      val freeBooksViewModelFactory: Factory
    }
  }
}

private val SEARCH_DEBOUNCE = 400.milliseconds

private data class Request(
  val language: FreeBookLanguage,
  val search: String,
)

private sealed interface Shelf {

  data object Loading : Shelf

  data object Error : Shelf

  data class Loaded(
    val request: Request,
    val books: List<FreeBook>,
  ) : Shelf
}

private data class Sheet(
  val book: FreeBook,
  val detail: Detail,
) {

  sealed interface Detail {

    data object Loading : Detail

    data object Error : Detail

    data class Loaded(val detail: FreeBookDetail) : Detail
  }
}

private fun FreeBook.toViewState(inLibrary: Set<BookId>) =
  FreeBookViewState(
    identifier = identifier,
    title = title,
    author = author,
    cover = coverUrl,
    inLibrary = id in inLibrary,
  )
