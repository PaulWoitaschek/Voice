package voice.core.playback

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import voice.core.data.BookId
import voice.core.playback.playstate.PlayStateManager

fun interface FileChangePlayback {
  suspend fun changeFiles(ids: Set<BookId>, save: suspend () -> Boolean): FileChangeResult
}

enum class FileChangeResult {
  Saved,
  Rejected,
  Deferred,
}

suspend fun PlayStateManager.awaitPause(ids: Set<BookId>) {
  // guard: A seek or load can defer a change even while playback is paused.
  if ((playState as? PlayStateManager.PlayState.Playing)?.bookId !in ids) delay(200.milliseconds)
  playStateFlow.first { it !is PlayStateManager.PlayState.Playing || it.bookId !in ids }
}
