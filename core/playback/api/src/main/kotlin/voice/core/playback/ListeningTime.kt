package voice.core.playback

import android.os.SystemClock
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import voice.core.data.BookId

@SingleIn(AppScope::class)
class ListeningTime(private val now: () -> Long) {

  @Inject constructor() : this(SystemClock::elapsedRealtime)

  val playing: StateFlow<Interval?>
    field = MutableStateFlow<Interval?>(null)

  private var total = Duration.ZERO
  private var lastStop = now()

  @get:Synchronized
  val elapsed: Duration
    get() = total + (playing.value?.elapsed ?: Duration.ZERO)

  @get:Synchronized
  val pausedFor: Duration
    get() = if (playing.value == null) (now() - lastStop).milliseconds else Duration.ZERO

  @Synchronized
  fun start(bookId: BookId) {
    if (playing.value?.bookId == bookId) return
    stop()
    playing.value = Interval(bookId, now())
  }

  @Synchronized
  fun stop() {
    val interval = playing.value ?: return
    lastStop = now()
    interval.stoppedAt = lastStop
    total += interval.elapsed
    playing.value = null
  }

  inner class Interval internal constructor(val bookId: BookId, private val startedAt: Long) {
    internal var stoppedAt: Long? = null

    val elapsed: Duration
      get() = synchronized(this@ListeningTime) { ((stoppedAt ?: now()) - startedAt).milliseconds }
  }
}
