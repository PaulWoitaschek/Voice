package voice.features.bookOverview.freeBooks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import voice.core.analytics.api.Analytics
import voice.core.data.BookId
import voice.core.data.repo.BookRepository
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.FreeBooksExperiment
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@SingleIn(AppScope::class)
@Inject
class LibraryFreeBooks(
  private val library: FreeBookLibrary,
  private val repo: BookRepository,
  private val navigator: Navigator,
  private val analytics: Analytics,
) {

  // product: the library offers undo for the last removed book, also when the player or a search
  // removed it
  private val removedBooks = Channel<RemovedFreeBook>(Channel.CONFLATED)

  internal val removed: Flow<RemovedFreeBook> = removedBooks.receiveAsFlow()

  internal fun open() {
    navigator.goTo(Destination.FreeBooks(Origin.Default))
  }

  internal suspend fun remove(id: BookId) {
    val book = repo.get(id) ?: return
    // order: first, so the player doesn't show a book that is gone
    navigator.remove(Destination.Playback(id))
    library.remove(id)
    analytics.event(
      "free_book_remove",
      mapOf("kind" to "series", "first" to library.isFirstFreeBook(id).toString()),
    )
    val _ = removedBooks.trySend(RemovedFreeBook(id, book.name))
  }

  internal suspend fun restore(id: BookId) {
    library.restore(id)
    analytics.event("free_book_restore", mapOf("kind" to "series"))
  }
}

@Composable
internal fun rememberRssSources(
  library: FreeBookLibrary,
  experiment: FreeBooksExperiment,
): Map<String, String>? {
  val enabled = experiment.inTestGroup.collectAsState(initial = null).value ?: return null
  return if (enabled) library.rssSources.collectAsState(initial = null).value else emptyMap()
}

internal data class RemovedFreeBook(
  val id: BookId,
  val name: String,
)
