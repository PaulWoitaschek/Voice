package voice.core.freebooks

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import voice.core.data.BookId

data class RssAddition(val bookId: BookId, val series: String?)

@SingleIn(AppScope::class)
@Inject
class RssAdditions {
  private val pending = Channel<RssAddition>(Channel.CONFLATED)
  val additions = pending.receiveAsFlow()

  fun added(bookId: BookId, series: String?) {
    val _ = pending.trySend(RssAddition(bookId, series))
  }
}
