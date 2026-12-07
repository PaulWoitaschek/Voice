package voice.features.bookOverview.splitBook

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import voice.core.analytics.api.Analytics
import voice.core.data.BookId
import voice.core.data.toUri
import voice.core.scanner.BookSplitter
import voice.core.scanner.MediaScanTrigger

@SingleIn(AppScope::class)
@Inject
class LibrarySplitter(
  private val bookSplitter: BookSplitter,
  private val mediaScanTrigger: MediaScanTrigger,
  private val analytics: Analytics,
) {

  // no replay, so only a library that's on screen while the books change offers the undo
  internal val changes: SharedFlow<SplitOrJoined>
    field = MutableSharedFlow<SplitOrJoined>(extraBufferCapacity = 1)

  internal suspend fun split(
    id: BookId,
    count: Int,
  ) {
    bookSplitter.split(id)
    analytics.event("books_split", mapOf("from" to "library"))
    mediaScanTrigger.scan(restartIfScanning = true)
    changes.emit(SplitOrJoined(folder = id.toUri(), splitInto = count))
  }

  internal suspend fun join(folder: Uri) {
    bookSplitter.join(folder)
    analytics.event("books_joined", mapOf("from" to "library"))
    mediaScanTrigger.scan(restartIfScanning = true)
    changes.emit(SplitOrJoined(folder = folder, splitInto = null))
  }

  // the scan brings the books back at their place, as their files are the same
  internal suspend fun undo(change: SplitOrJoined) {
    if (change.splitInto == null) {
      bookSplitter.split(BookId(change.folder))
    } else {
      bookSplitter.join(change.folder)
    }
    mediaScanTrigger.scan(restartIfScanning = true)
  }
}

internal data class SplitOrJoined(
  val folder: Uri,
  // the number of books of a split, null for a join
  val splitInto: Int?,
)
