package voice.features.bookOverview.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.playback.PlayerController
import voice.core.playback.overlay

internal class LiveBook(val index: Int, val book: Book) {
  fun <T> replaceIn(rows: List<T>, row: T): List<T> = rows.toMutableList().apply { set(index, row) }
}

// ux: the stored position of the playing book lags behind
@Composable
internal fun <T> List<T>.liveBook(
  currentBookId: BookId?,
  playerController: PlayerController,
  book: (T) -> Book,
): LiveBook? {
  if (currentBookId == null) return null
  val index = remember(this, currentBookId) { indexOfFirst { book(it).id == currentBookId } }
  if (index < 0) return null
  val playback =
    remember(currentBookId) { playerController.livePlaybackStateFlow(currentBookId) }
      .collectAsStateWithLifecycle(initialValue = null)
      .value ?: return null
  return LiveBook(index, book(get(index)).overlay(playback))
}
