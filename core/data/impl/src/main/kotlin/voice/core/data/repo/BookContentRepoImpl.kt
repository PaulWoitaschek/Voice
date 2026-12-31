package voice.core.data.repo

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.isStreamed
import voice.core.data.repo.internals.dao.BookContentDao

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
public class BookContentRepoImpl(private val dao: BookContentDao) : BookContentRepo {

  private val cacheMutex = Mutex()

  // guard: The screen drops expired undo actions without notifying the repository.
  internal val pendingEpisodeBookmarks = WeakHashMap<DeletedBookmark, BookPosition>()

  // guard: File lengths can change while all fields of the book stay equal.
  private class Snapshot(val books: List<BookContent>)

  private val cache = MutableStateFlow<Snapshot?>(null)

  private suspend fun fillCache() {
    if (cache.value == null) withBooksLocked {}
  }

  internal suspend fun <T> withBooksLocked(block: suspend (List<BookContent>) -> T): T {
    return withContext(Dispatchers.IO) {
      cacheMutex.withLock {
        val books = cache.value?.books ?: dao.all().also { cache.value = Snapshot(it) }
        block(books)
      }
    }
  }

  override fun flow(): Flow<List<BookContent>> {
    return cache.onStart { fillCache() }.filterNotNull().map { it.books }
  }

  override suspend fun all(): List<BookContent> {
    fillCache()
    return cache.value!!.books
  }

  override fun flow(id: BookId): Flow<BookContent?> {
    return flow().map { contents -> contents.find { it.id == id } }
  }

  override suspend fun get(id: BookId): BookContent? {
    fillCache()
    return cache.value!!.books.find { it.id == id }
  }

  override suspend fun setAllInactiveExcept(ids: List<BookId>) {
    val active = ids.toSet()
    updateBooks { content ->
      if (content.id.isStreamed || content.id in active || !content.isActive) content
      else content.copy(isActive = false)
    }
  }

  internal suspend fun updateBooks(update: suspend (BookContent) -> BookContent) {
    withBooksLocked { current ->
      val changed = current.mapNotNull { book -> update(book).takeIf { it != book } }
      save(current, changed)
    }
  }

  override suspend fun put(content: BookContent) {
    put(listOf(content))
  }

  override suspend fun put(contents: List<BookContent>) {
    if (contents.isEmpty()) return
    withBooksLocked { current -> save(current, contents) }
  }

  private suspend fun save(current: List<BookContent>, contents: List<BookContent>) {
    if (contents.isEmpty()) return
    dao.insertAll(contents)
    publish(current, contents)
  }

  internal fun publish(current: List<BookContent>, contents: List<BookContent>) {
    val ids = contents.mapTo(mutableSetOf()) { it.id }
    cache.value = Snapshot(current.filterNot { it.id in ids } + contents)
  }
}
