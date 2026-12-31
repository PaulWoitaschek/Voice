package voice.features.bookOverview.bottomSheet

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.category
import voice.core.data.isAudioSeries
import voice.core.data.isRemote
import voice.core.data.isStreamed
import voice.core.data.repo.BookRepository
import voice.core.data.rssFeedId
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.FreeBooksExperiment
import voice.core.playback.PlayerController
import voice.core.playback.overlay
import voice.core.scanner.FoundBookLocation
import voice.core.scanner.FoundBookLocator
import voice.features.bookOverview.di.BookActionsScope
import voice.features.bookOverview.freeBooks.rememberRssSources
import voice.features.bookOverview.overview.toItemViewState
import voice.features.bookOverview.select.BookSelectionRequests
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@SingleIn(BookActionsScope::class)
@Inject
class BottomSheetViewModel(
  private val bookId: BookId,
  private val viewModels: Set<@JvmSuppressWildcards BottomSheetItemViewModel>,
  private val repo: BookRepository,
  private val serverAccount: ServerAccount,
  private val serverDownloads: ServerDownloads,
  private val navigator: Navigator,
  private val playerController: PlayerController,
  private val bookSelectionRequests: BookSelectionRequests,
  private val foundBookLocator: FoundBookLocator,
  private val freeBookLibrary: FreeBookLibrary,
  private val freeBooksExperiment: FreeBooksExperiment,
) {

  private val scope = MainScope()

  @Composable
  internal fun state(): EditBookBottomSheetState? {
    val book = remember { book() }.collectAsStateWithLifecycle(initialValue = null).value
    val items =
      produceState<List<BottomSheetItem>?>(initialValue = null) {
          value = viewModels.flatMap { it.items(bookId) }.toSet().sorted()
        }
        .value
    val server = remember {
      serverAccount.serverName.map(::ServerName)
    }
      .collectAsState(initial = null)
      .value
    val download =
      if (bookId.isStreamed) {
        remember {
            serverDownloads.states
              .map { it[bookId] ?: BookDownloadState.NotDownloaded }
              .distinctUntilChanged()
          }
          .collectAsState(initial = null)
          .value ?: return null
      } else {
        null
      }
    val needsSdCard =
      bookId.isStreamed &&
        remember { serverDownloads.storage.map { it.sdCardMissing } }
          .collectAsState(initial = false)
          .value
    val askForNotifications =
      produceState<Boolean?>(initialValue = null) {
          value = bookId.isStreamed && serverDownloads.shouldAskForNotifications()
        }
        .value
    val canSelect = remember { bookSelectionRequests.canSelect }.collectAsState(null).value
    val feedId = bookId.rssFeedId
    val feedName =
      if (feedId != null) {
        val sources = rememberRssSources(freeBookLibrary, freeBooksExperiment) ?: return null
        sources[feedId]
      } else null
    val location =
      produceState<Located?>(initialValue = null) {
          value = Located(foundBookLocator.locate(bookId))
        }
        .value
    if (
      book == null ||
        items == null ||
        server == null ||
        askForNotifications == null ||
        canSelect == null ||
        location == null
    ) {
      return null
    }
    val actions =
      listOfNotNull(
        BottomSheetItem.Select.takeIf { canSelect },
        BottomSheetItem.SplitOrJoin.takeIf { location.location != null },
        BottomSheetItem.MoreFromFeed.takeIf { feedName != null },
        BottomSheetItem.AddChapters.takeIf { feedName != null },
      )
    return EditBookBottomSheetState(
      book = book.toItemViewState(),
      category = book.category,
      items = (items + download?.items().orEmpty() + actions).toSet().sorted(),
      feedName = feedName,
      source = source(server.name, download),
      download = download,
      bookSize =
        book.chapters.takeIf { chapters -> chapters.all { it.fileSize > 0 } }?.sumOf { it.fileSize }
          ?: 0L,
      needsSdCard = needsSdCard,
      askForNotifications = askForNotifications,
    )
  }

  // product: with books only on the device there is nothing to tell apart
  private fun source(
    serverName: String?,
    download: BookDownloadState?,
  ): BookSource? {
    val downloaded =
      if (download is BookDownloadState.Downloaded) BookSource.Download.Done
      else BookSource.Download.None
    if (bookId.rssFeedId != null) return BookSource.RssFeed(downloaded)
    // product: a free book always tells where it comes from, as it is no file of the listener
    if (bookId.isAudioSeries) return BookSource.AudioSeries(downloaded)
    if (serverName == null) return null
    if (!bookId.isRemote) return BookSource.Device
    return BookSource.Server(name = serverName, download = downloaded)
  }

  private fun book(): Flow<Book> {
    val book =
      repo
        .flow(bookId)
        .onEach { book ->
          // guard: with no book there is no menu to show, and an invisible one would swallow the
          // next back press
          if (book == null) onClose()
        }
        .filterNotNull()
    // ux: the stored position of the playing book lags behind
    return book.combine(playerController.livePlaybackStateFlow(bookId)) { book, livePlaybackState ->
      livePlaybackState?.let(book::overlay) ?: book
    }
  }

  /**
   * guard: Returns once the item is handled, e.g. when the sheet it opens has its state. The work
   * itself runs in this scope, so it completes even if the caller goes away.
   */
  internal suspend fun onItemClick(item: BottomSheetItem) {
    scope
      .launch {
        when (item) {
          BottomSheetItem.Download,
          BottomSheetItem.RetryDownload -> serverDownloads.download(bookId)
          BottomSheetItem.StopDownload,
          BottomSheetItem.RemoveDownload -> serverDownloads.remove(bookId)
          BottomSheetItem.MoreFromFeed,
          BottomSheetItem.AddChapters ->
            navigator.goTo(
              Destination.AddRssFeed(
                origin = Origin.Default,
                sourceId = bookId.rssFeedId,
                appendTo = bookId.takeIf { item == BottomSheetItem.AddChapters },
              ),
            )
          BottomSheetItem.Select -> bookSelectionRequests.select(listOf(bookId))
          BottomSheetItem.SplitOrJoin ->
            foundBookLocator.locate(bookId)?.let { navigator.goTo(it.toDestination()) }
          else ->
            viewModels.forEach {
              it.onItemClick(bookId, item)
            }
        }
      }
      .join()
  }

  internal fun onAskedForNotifications() {
    scope.launch {
      serverDownloads.onAskedForNotifications()
    }
  }

  internal fun onClose() {
    navigator.remove(Destination.BookActions(bookId))
  }
}

private class ServerName(val name: String?)

private class Located(val location: FoundBookLocation?)

internal fun FoundBookLocation.toDestination(): Destination =
  Destination.FindBooks(uri = folder, origin = Origin.Default, added = true, focus = row)

private fun BookDownloadState.items(): List<BottomSheetItem> =
  when (this) {
    BookDownloadState.NotDownloaded -> listOf(BottomSheetItem.Download)
    is BookDownloadState.Downloading -> listOf(BottomSheetItem.StopDownload)
    BookDownloadState.Failed ->
      listOf(BottomSheetItem.RetryDownload, BottomSheetItem.RemoveDownload)
    is BookDownloadState.Downloaded -> listOf(BottomSheetItem.RemoveDownload)
  }
