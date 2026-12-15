package voice.features.freeBooks

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import voice.core.freebooks.FreeBook
import voice.core.freebooks.FreeBookCatalog
import voice.core.freebooks.FreeBookDetail
import voice.core.freebooks.FreeBookGenre
import voice.core.freebooks.FreeBookLanguage
import voice.core.freebooks.FreeBookLanguageStore
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.work
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@AssistedInject
class FreeBooksViewModel(
  private val catalog: FreeBookCatalog,
  private val library: FreeBookLibrary,
  private val languageStore: FreeBookLanguageStore,
  private val navigator: Navigator,
  private val analytics: Analytics,
  private val samplePlayer: SamplePlayer,
  dispatcherProvider: DispatcherProvider,
  @Assisted private val origin: Origin,
) {

  private val scope = MainScope(dispatcherProvider)

  val query = TextFieldState()

  private var genre by mutableStateOf<FreeBookGenre?>(null)
  private var shelf by mutableStateOf<Shelf>(Shelf.Loading)
  private var retries by mutableIntStateOf(0)
  private var loadingMore: Job? = null

  private var sheet by mutableStateOf<Sheet?>(null)
  private var loadingDetail: Job? = null
  private var adding = false

  private var searchTracked = false

  @Composable
  internal fun viewState(): FreeBooksViewState {
    val language = remember { languageStore.data }.collectAsState(initial = null).value
    val inLibrary = remember { library.identifiers }.collectAsState(initial = emptySet()).value
    val sample = remember { samplePlayer.state }.collectAsState().value
    val search = search()
    val genre = genre
    LaunchedEffect(language, search, genre, retries) {
      if (language != null) load(Request(language, search, genre))
    }
    // guard: for one frame after a new language or search, the shelf still holds the old books
    val shown =
      shelf.takeUnless {
        it is Shelf.Loaded && it.request != language?.let { Request(it, search, genre) }
      } ?: Shelf.Loading
    return FreeBooksViewState(
      language = language,
      genre = genre,
      content =
        when (shown) {
          Shelf.Loading -> FreeBooksContent.Loading
          Shelf.Error -> FreeBooksContent.Error
          is Shelf.Loaded ->
            if (shown.books.isEmpty()) {
              FreeBooksContent.Empty(shown.request.search, shown.request.genre)
            } else {
              FreeBooksContent.Books(
                books = shown.books.map { it.toViewState(inLibrary) },
                more = shown.more,
              )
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
                  )
              },
            // product: one or two reviews say too little to show
            rating = sheet.book.rating?.takeIf { it.reviews >= MIN_REVIEWS }?.average,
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
    // ux: a listener who comes back to the screen finds the books where they left them
    if ((shelf as? Shelf.Loaded)?.request == request) return
    loadingMore?.cancel()
    shelf = Shelf.Loading
    if (request.search.isNotEmpty() && !searchTracked) {
      searchTracked = true
      analytics.event("free_books_search")
    }
    val page = catalog.books(request.language, request.search, genre = request.genre)
    shelf =
      // guard: a language without a book is a wrong answer, as each language in the list has books
      if (
        page == null || (page.books.isEmpty() && request.search.isEmpty() && request.genre == null)
      ) {
        Shelf.Error
      } else {
        Shelf.Loaded(
          request = request,
          books = page.books,
          page = 1,
          more = if (page.hasMore) FreeBooksContent.More.Available else FreeBooksContent.More.None,
        )
      }
  }

  internal fun onRetry() {
    shelf = Shelf.Loading
    retries++
  }

  internal fun onLoadMore() {
    val loaded = shelf as? Shelf.Loaded ?: return
    if (
      loaded.more != FreeBooksContent.More.Available && loaded.more != FreeBooksContent.More.Failed
    ) {
      return
    }
    shelf = loaded.copy(more = FreeBooksContent.More.Loading)
    loadingMore = scope.launch {
      val page =
        catalog.books(
          language = loaded.request.language,
          search = loaded.request.search,
          page = loaded.page + 1,
          genre = loaded.request.genre,
        )
      shelf =
        if (page == null) {
          loaded.copy(more = FreeBooksContent.More.Failed)
        } else {
          loaded.copy(
            // product: a book that is already on the shelf doesn't come again with another
            // recording. This also drops a book that comes twice, as the order by downloads moves
            // between two requests.
            books = (loaded.books + page.books).distinctBy { it.work },
            page = loaded.page + 1,
            more =
              if (page.hasMore) FreeBooksContent.More.Available else FreeBooksContent.More.None,
          )
        }
    }
  }

  internal fun onLanguageSelect(language: FreeBookLanguage) {
    scope.launch {
      if (languageStore.data.first() == language) return@launch
      val _ = languageStore.updateData { language }
      analytics.event("free_books_language", mapOf("language" to language.code))
    }
  }

  internal fun onGenreSelect(genre: FreeBookGenre?) {
    if (this.genre == genre) return
    this.genre = genre
    if (genre != null) {
      analytics.event("free_books_genre", mapOf("genre" to genre.analyticsName))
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
      val detail = catalog.detail(book.identifier)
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
    analytics.event("free_book_sample")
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
      if (detail.book.identifier !in library.identifiers.first()) {
        val _ = library.add(detail)
        analytics.event(
          "free_book_add",
          mapOf("count" to library.identifiers.first().size.toString()),
        )
      }
      sheet = null
      adding = false
      when (origin) {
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
    fun create(origin: Origin): FreeBooksViewModel

    @ContributesTo(AppScope::class)
    interface Provider {
      val freeBooksViewModelFactory: Factory
    }
  }
}

private val SEARCH_DEBOUNCE = 400.milliseconds
private const val MIN_REVIEWS = 3

private data class Request(
  val language: FreeBookLanguage,
  val search: String,
  val genre: FreeBookGenre?,
)

private sealed interface Shelf {

  data object Loading : Shelf

  data object Error : Shelf

  data class Loaded(
    val request: Request,
    val books: List<FreeBook>,
    val page: Int,
    val more: FreeBooksContent.More,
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

private fun FreeBook.toViewState(inLibrary: Set<String>) =
  FreeBookViewState(
    identifier = identifier,
    title = title,
    author = author,
    cover = coverUrl,
    inLibrary = identifier in inLibrary,
  )
