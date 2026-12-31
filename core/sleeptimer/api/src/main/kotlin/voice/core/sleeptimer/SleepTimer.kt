package voice.core.sleeptimer

import kotlin.time.Duration
import kotlinx.coroutines.flow.StateFlow
import voice.core.data.ChapterId

interface SleepTimer {
  val state: StateFlow<SleepTimerState>

  fun enable(mode: SleepTimerMode)

  fun disable()
}

data class ChapterTarget(val chapterId: ChapterId, val startMs: Long)

sealed interface SleepTimerState {

  data object Disabled : SleepTimerState

  sealed interface Enabled : SleepTimerState {
    data class WithEndOfChapter(val chapter: ChapterTarget? = null) : Enabled

    @JvmInline value class WithDuration(val leftDuration: Duration) : Enabled
  }

  val enabled: Boolean
    get() =
      when (this) {
        Disabled -> false
        is Enabled -> true
      }
}

sealed interface SleepTimerMode {
  data class TimedWithDuration(val duration: Duration) : SleepTimerMode

  data object TimedWithDefault : SleepTimerMode

  data class EndOfChapter(val chapter: ChapterTarget? = null) : SleepTimerMode
}
