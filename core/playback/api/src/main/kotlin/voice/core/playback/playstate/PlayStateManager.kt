package voice.core.playback.playstate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ChapterId

@SingleIn(AppScope::class)
@Inject
class PlayStateManager {

  private val remoteWrite = Mutex()
  private val loading = CopyOnWriteArrayList<BookId>()
  @Volatile private var loaded: LoadedChapter? = null

  val playStateFlow: StateFlow<PlayState>
    field = MutableStateFlow<PlayState>(PlayState.Paused)

  var playState: PlayState
    set(value) {
      playStateFlow.value = value
    }
    get() = playStateFlow.value

  suspend fun <T> writeRemotePositions(write: suspend () -> T): T = remoteWrite.withLock { write() }

  suspend fun <T> loadBook(bookId: BookId, load: suspend () -> T): T {
    // order: A write in progress must finish before the player reads the start position.
    remoteWrite.withLock { loading += bookId }
    try {
      return load()
    } finally {
      loading -= bookId
    }
  }

  fun onChapterChanged(bookId: BookId?, chapterId: ChapterId?) {
    loaded = if (bookId != null && chapterId != null) LoadedChapter(bookId, chapterId) else null
  }

  fun canStoreRemotePosition(original: BookContent, current: BookContent): Boolean {
    if (!canApplyRemotePosition(original, current)) return false
    val chapter = loaded ?: return true
    return chapter.bookId != original.id || chapter.chapterId !in current.chapters
  }

  fun canApplyRemotePosition(original: BookContent, current: BookContent): Boolean =
    original.id !in loading &&
      playState != PlayState.Playing(original.id) &&
      current.chapters == original.chapters &&
      current.currentChapter == original.currentChapter &&
      current.positionInChapter == original.positionInChapter &&
      current.lastPlayedAt == original.lastPlayedAt

  private data class LoadedChapter(val bookId: BookId, val chapterId: ChapterId)

  sealed interface PlayState {
    data class Playing(val bookId: BookId) : PlayState

    data object Paused : PlayState
  }
}
