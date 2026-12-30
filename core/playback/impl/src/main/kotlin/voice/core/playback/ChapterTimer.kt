package voice.core.playback

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.store.CurrentBookStore
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerState

@Inject
class ChapterTimer(
  private val sleepTimer: Lazy<SleepTimer>,
  private val selection: CurrentBookStore,
  private val dispatchers: DispatcherProvider,
) {
  suspend fun disableFor(finished: Collection<BookId>) {
    if (finished.isEmpty()) return
    withContext(dispatchers.mainImmediate) {
      if (selection.data.first() !in finished) return@withContext
      val timer = sleepTimer.value
      if (timer.state.value is SleepTimerState.Enabled.WithEndOfChapter) timer.disable()
    }
  }
}
