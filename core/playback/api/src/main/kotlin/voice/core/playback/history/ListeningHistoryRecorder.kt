package voice.core.playback.history

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.data.isUndoableJump
import voice.core.data.repo.ListeningHistoryRepo
import voice.core.playback.stats.ListeningTallyRecorder

data class PlaybackPosition(
  val bookId: BookId,
  val chapterId: ChapterId,
  val time: Long,
)

data class Jump(
  val from: PlaybackPosition,
  val to: PlaybackPosition?,
  val type: ListeningEvent.Type,
  val at: Instant,
)

@SingleIn(AppScope::class)
@Inject
class ListeningHistoryRecorder(
  private val repo: ListeningHistoryRepo,
  private val clock: Clock,
  private val scope: CoroutineScope,
  private val tally: ListeningTallyRecorder,
) {

  val lastJump: StateFlow<Jump?>
    field = MutableStateFlow<Jump?>(null)

  // product: a shake starts the timer again, and its next stop is still the same night
  private var sleepTimerStopped = false

  // order: Play and the next timer can start before the automatic rewind finishes.
  private var afterTimerStop: MutableList<() -> Unit>? = null

  fun recordSleepTimerEnded(rewind: Job?, position: () -> PlaybackPosition?) {
    val paused = position() ?: return
    fun stop(at: PlaybackPosition) =
      record(ListeningEvent.Type.SleepTimerEnded, ListeningEvent.Source.SleepTimer, at)

    if (rewind?.isActive != true) {
      stop(paused)
      return
    }

    val waiting = mutableListOf<() -> Unit>()
    afterTimerStop = waiting
    rewind.invokeOnCompletion { cause ->
      afterTimerStop = null
      // guard: A jump cancels the rewind and changes the live position.
      stop(if (cause == null) position() ?: paused else paused)
      waiting.forEach { it() }
    }
  }

  fun record(
    type: ListeningEvent.Type,
    source: ListeningEvent.Source,
    position: PlaybackPosition,
    to: PlaybackPosition? = null,
  ) {
    afterTimerStop?.let {
      it += { record(type, source, position, to) }
      return
    }
    val event =
      ListeningEvent(
        bookId = position.bookId,
        type = type,
        source = source,
        atMillis = clock.now().toEpochMilliseconds(),
        chapterId = position.chapterId,
        time = position.time,
        toChapterId = to?.chapterId,
        toTime = to?.time,
      )
    updateLastJump(event, position, to)
    countSleepTimer(type, position.bookId)
    scope.launch {
      repo.add(event)
    }
  }

  private fun countSleepTimer(
    type: ListeningEvent.Type,
    bookId: BookId,
  ) {
    when (type) {
      ListeningEvent.Type.SleepTimerStarted -> sleepTimerStopped = false
      ListeningEvent.Type.SleepTimerEnded -> {
        if (!sleepTimerStopped) tally.add(bookId, "sleep_timer_night")
        sleepTimerStopped = true
      }
      ListeningEvent.Type.SleepTimerExtended -> tally.add(bookId, "sleep_timer_shake")
      else -> Unit
    }
  }

  fun clearJumpFor(ids: Set<BookId>) {
    val jump = lastJump.value ?: return
    if (jump.from.bookId in ids) clearJump(jump)
  }

  fun clearJump(jump: Jump) {
    lastJump.compareAndSet(jump, null)
  }

  private fun updateLastJump(
    event: ListeningEvent,
    from: PlaybackPosition,
    to: PlaybackPosition?,
  ) {
    when {
      event.type == ListeningEvent.Type.JumpBack -> lastJump.value = null
      event.isUndoableJump() ->
        lastJump.value =
          Jump(
            from = from,
            to = to,
            type = event.type,
            at = Instant.fromEpochMilliseconds(event.atMillis),
          )
    }
  }
}
