package voice.core.data.repo

import kotlinx.coroutines.flow.Flow
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent

public interface ListeningHistoryRepo {

  public fun events(bookId: BookId): Flow<List<ListeningEvent>>

  public suspend fun add(event: ListeningEvent)

  public suspend fun moveToBook(
    from: List<BookId>,
    to: BookId,
    chapters: Map<ChapterId, ChapterId>,
  )
}
