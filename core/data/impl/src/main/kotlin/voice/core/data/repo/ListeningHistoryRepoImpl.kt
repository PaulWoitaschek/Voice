package voice.core.data.repo

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import kotlinx.coroutines.flow.Flow
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.data.repo.internals.dao.ListeningEventDao

@ContributesBinding(AppScope::class)
public class ListeningHistoryRepoImpl
internal constructor(
  private val dao: ListeningEventDao,
) : ListeningHistoryRepo {

  override fun events(bookId: BookId): Flow<List<ListeningEvent>> = dao.events(bookId)

  override suspend fun add(event: ListeningEvent) {
    dao.insert(event)
    dao.keepNewest(event.bookId, MAX_EVENTS_PER_BOOK)
  }

  internal companion object {
    /** product: Enough for a few dozen listening sessions, while the table stays small. */
    const val MAX_EVENTS_PER_BOOK = 250
  }
}

internal suspend fun ListeningEventDao.moveHistory(
  from: List<BookId>,
  to: BookId,
  chapters: Map<ChapterId, ChapterId>,
) {
  chapters.forEach { (old, new) ->
    moveChapter(from = from, to = to, oldChapterId = old, newChapterId = new)
  }
  chapters.forEach { (old, new) ->
    if (old != new) moveJumpTarget(bookId = to, oldChapterId = old, newChapterId = new)
  }
  keepNewest(to, ListeningHistoryRepoImpl.MAX_EVENTS_PER_BOOK)
}
