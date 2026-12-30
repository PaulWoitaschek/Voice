package voice.features.bookOverview.series

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesTo
import kotlinx.coroutines.flow.map
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.ServerLibrary
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.category
import voice.core.data.repo.BookRepository
import voice.core.data.rssFeedId
import voice.core.data.seriesPart
import voice.core.data.store.CurrentBookStore
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.FreeBooksExperiment
import voice.core.playback.PlayerController
import voice.core.playback.playstate.PlayStateManager
import voice.features.bookOverview.freeBooks.rememberRssSources
import voice.features.bookOverview.overview.CurrentBook
import voice.features.bookOverview.overview.Series
import voice.features.bookOverview.overview.inSeries
import voice.features.bookOverview.overview.liveBook
import voice.features.bookOverview.overview.rememberServerBookStates
import voice.features.bookOverview.overview.series
import voice.features.bookOverview.overview.toItemViewState
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@AssistedInject
class SeriesViewModel(
  private val repo: BookRepository,
  private val navigator: Navigator,
  private val playerController: PlayerController,
  private val currentBookStore: CurrentBookStore,
  private val playStateManager: PlayStateManager,
  private val serverLibrary: ServerLibrary,
  private val serverDownloads: ServerDownloads,
  private val freeBookLibrary: FreeBookLibrary,
  private val freeBooksExperiment: FreeBooksExperiment,
  @Assisted private val name: String,
) {

  @Composable
  internal fun viewState(): SeriesViewState? {
    val books = remember { repo.flow() }.collectAsState(initial = null).value ?: return null
    // ux: the button would say Continue for a moment before it says Pause
    val currentBookId =
      (remember { currentBookStore.data.map(::CurrentBook) }.collectAsState(initial = null).value
          ?: return null)
        .id
    val playState = remember { playStateManager.playStateFlow }.collectAsState().value
    val serverStates = rememberServerBookStates(serverLibrary, serverDownloads)
    val series = remember(books) { books.inSeries(name).series().singleOrNull() }
    LaunchedEffect(series == null) {
      if (series == null) {
        navigator.remove(Destination.Series(name))
      }
    }
    if (series == null) return null
    val feedId = remember(series) { series.books.map { it.id.rssFeedId }.distinct().singleOrNull() }
    val feed =
      if (feedId != null) {
        val sources = rememberRssSources(freeBookLibrary, freeBooksExperiment) ?: return null
        sources[feedId]?.let { SeriesViewState.Feed(feedId, it) }
      } else null
    val live = series.books.liveBook(currentBookId, playerController) { it }
    // perf: only a change of category affects the covers, finished count or action
    val header =
      remember(series, live?.index, live?.book?.category) {
        if (live == null || live.book.category == series.books[live.index].category) series
        else Series(series.key, series.name, live.replaceIn(series.books, live.book))
      }
    val playingId = (playState as? PlayStateManager.PlayState.Playing)?.bookId
    val action =
      remember(header, playingId) {
        val playingBook = header.books.find { it.id == playingId }
        (playingBook ?: header.inProgress ?: header.firstUnfinished)?.let { book ->
          SeriesViewState.Action(
            bookId = book.id,
            part = book.seriesPart,
            continues = book.category == BookCategory.CURRENT,
            playing = book.id == playingId,
          )
        }
      }
    fun Book.row() =
      SeriesViewState.Book(
        // ux: the header names the author already
        book =
          toItemViewState(serverStates).let {
            if (it.author == series.author) it.copy(author = null) else it
          },
        part = seriesPart,
        finished = category == BookCategory.FINISHED,
        current = id == currentBookId,
        playing = id == playingId,
      )
    val stored =
      remember(series, serverStates, currentBookId, playingId) {
        series.books.map { it.row() }
      }
    return SeriesViewState(
      key = series.key,
      name = series.name,
      author = series.author,
      feed = feed,
      covers = header.covers,
      bookCount = series.books.size,
      finishedCount = header.finishedCount,
      action = action,
      books = live?.replaceIn(stored, live.book.row()) ?: stored,
    )
  }

  internal fun onActionClick(id: BookId) {
    playerController.playPause(id)
  }

  internal fun onBookClick(id: BookId) {
    navigator.goTo(Destination.Playback(id))
  }

  internal fun onBookLongClick(id: BookId) {
    navigator.goTo(Destination.BookActions(id))
  }

  internal fun onAuthorClick(author: String) {
    navigator.goTo(Destination.Author(author))
  }

  internal fun onMoreClick() {
    navigator.goTo(Destination.SeriesActions(name))
  }

  internal fun onFeedClick(feedId: String) {
    navigator.goTo(Destination.AddRssFeed(Origin.Default, sourceId = feedId))
  }

  internal fun onCloseClick() {
    navigator.goBack()
  }

  @AssistedFactory
  interface Factory {
    fun create(name: String): SeriesViewModel

    @ContributesTo(AppScope::class)
    interface Provider {
      val seriesViewModelFactory: Factory
    }
  }
}
