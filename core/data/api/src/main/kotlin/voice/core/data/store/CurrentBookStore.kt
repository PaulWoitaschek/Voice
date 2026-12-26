package voice.core.data.store

import kotlinx.coroutines.flow.Flow
import voice.core.data.BookId

public class CurrentBookStore(
  public val data: Flow<BookId?>,
  private val update: Update<BookId?>,
  private val isActive: suspend (BookId) -> Boolean,
) {

  public suspend fun selectPlaying(bookId: BookId) {
    select(bookId) { true }
  }

  @IgnorableReturnValue
  public suspend fun replaceIfCurrent(
    expected: BookId?,
    next: BookId?,
    allowed: suspend () -> Boolean = { true },
  ): BookId? = select(next) { it == expected && allowed() }

  public suspend fun clearIf(matches: (BookId) -> Boolean) {
    select(null) { it != null && matches(it) }
  }

  public suspend fun followMove(sources: Set<BookId>, destination: BookId) {
    if (sources.isEmpty()) return
    select(destination) { it in sources }
  }

  @IgnorableReturnValue
  private suspend fun select(next: BookId?, allowed: suspend (BookId?) -> Boolean): BookId? =
    update { current ->
      if (current != next && (next == null || isActive(next)) && allowed(current)) next else current
    }
}
