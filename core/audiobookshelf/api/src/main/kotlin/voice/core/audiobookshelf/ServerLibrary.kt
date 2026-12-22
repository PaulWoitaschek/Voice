package voice.core.audiobookshelf

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import voice.core.data.BookId

interface ServerLibrary {

  val syncing: StateFlow<Boolean>

  val reachability: StateFlow<ServerReachability>

  val unavailableBooks: Flow<Set<BookId>>

  val libraries: Flow<List<PickedLibrary>>

  fun sync(force: Boolean = false)

  fun refreshBook(bookId: BookId)

  suspend fun refreshProgress(bookId: BookId)

  suspend fun updateBook(
    bookId: BookId,
    edit: ServerBookEdit,
  ): ServerEdit
}

data class PickedLibrary(
  val id: String,
  val name: String,
)

enum class ServerReachability {
  Unknown,
  Reachable,
  Unreachable,
}

data class ServerBookEdit(
  val title: String? = null,
  val author: String? = null,
  val series: String? = null,
  val part: String? = null,
)

enum class ServerEdit {
  Saved,
  NotAllowed,
  Unreachable,
  Failed,
}
