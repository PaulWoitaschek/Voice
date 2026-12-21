package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.Response
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.SyncedBookmarksStore
import voice.core.audiobookshelf.api.AbsBookmark
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.api.BookmarkRequest
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.data.Book
import voice.core.data.Bookmark
import voice.core.data.markForPosition
import voice.core.data.repo.BookRepository
import voice.core.data.repo.BookmarkRepo

/**
 * format: Brings bookmarks over in both directions. The server only knows a time and a title, so a
 * bookmark is identified by its book and the second it points to.
 */
@SingleIn(AppScope::class)
@Inject
internal class BookmarkSync(
  private val http: AudiobookshelfHttp,
  private val bookRepository: BookRepository,
  private val bookmarkRepo: BookmarkRepo,
  private val syncedBookmarksStore: SyncedBookmarksStore,
  private val accountStore: AccountStore,
) {

  private val mutex = Mutex()

  suspend fun sync(
    account: Account,
    serverBookmarks: List<AbsBookmark>,
    books: List<Book>? = null,
  ) = mutex.withLock {
    if (!accountStore.isCurrent(account)) return@withLock
    val api = http.authenticatedApi(account)
    val remoteBooks = books ?: bookRepository.all()
    val serverByItem = serverBookmarks.groupBy { it.libraryItemId }
    val synced = syncedBookmarksStore.data.first().toMutableMap()
    val syncedByBook = synced.keys.groupBy { it.substringBeforeLast('@') }
    try {
      remoteBooks.forEach { book ->
        val itemId = account.itemId(book.id) ?: return@forEach
        val server = serverByItem[itemId].orEmpty()
        val previousKeys = syncedByBook[book.id.value].orEmpty()
        syncBook(account, api, book, itemId, server, previousKeys, synced)
      }
    } catch (_: IOException) {} finally {
      accountStore.withLoginLock {
        if (accountStore.isCurrent(account)) syncedBookmarksStore.updateData { synced.toMap() }
      }
    }
  }

  private suspend fun syncBook(
    account: Account,
    api: AudiobookshelfApi,
    book: Book,
    itemId: String,
    server: List<AbsBookmark>,
    previousKeys: List<String>,
    synced: MutableMap<String, String>,
  ) {
    val local = bookmarkRepo.bookmarks(book.content).groupBy { book.key(book.secondOf(it)) }
    val onServer = server.groupBy { book.key(it.time.toLong()) }
    val validTimes = 0.0..book.duration / 1000.0
    for (key in previousKeys) {
      if (key !in local && key !in onServer) synced -= key
    }
    for (key in onServer.keys + local.keys) {
      val here = local[key].orEmpty()
      val there = onServer[key].orEmpty()
      // guard: after a collision, the surviving note can be a different one with the same title.
      if (here.size > 1 || there.size > 1) {
        synced -= key
        continue
      }
      // guard: clamping a note to the old files looks like a deletion at its original time.
      if (
        there.any { it.time !in validTimes } || here.any { it.timeInBook(book) > book.duration }
      ) {
        if (here.isEmpty()) synced -= key
        continue
      }
      val change = book.change(here.singleOrNull(), there.singleOrNull(), synced[key]) ?: continue
      if (!accountStore.isCurrent(account)) return
      val title =
        when (change) {
          is BookmarkChange.Receive -> {
            val replacement =
              change.remote?.let { remote ->
                change.local?.copy(title = remote.title) ?: book.bookmarkAt(remote)
              }
            val saved = accountStore.withLoginLock {
              accountStore.isCurrent(account) &&
                bookmarkRepo.replaceBookmark(change.local, replacement)
            }
            if (!saved) continue
            change.remote?.let { it.title.orEmpty() }
          }
          is BookmarkChange.Send -> {
            val response =
              if (there.isEmpty()) api.addBookmark(itemId, change.request)
              else api.updateBookmark(itemId, change.request)
            if (!response.isSuccessful) continue
            change.request.title
          }
          is BookmarkChange.Delete -> {
            if (!api.deleteBookmark(itemId, change.time.asPathSegment()).isSuccessfulOrGone())
              continue
            null
          }
          is BookmarkChange.Agreed -> change.title
        }
      if (title == null) synced -= key else synced[key] = title
    }
  }

  private fun Book.key(second: Long): String = "${id.value}@$second"
}

private sealed interface BookmarkChange {
  data class Receive(val local: Bookmark?, val remote: AbsBookmark?) : BookmarkChange

  data class Send(val request: BookmarkRequest) : BookmarkChange

  data class Delete(val time: Double) : BookmarkChange

  data class Agreed(val title: String) : BookmarkChange
}

private fun Book.change(
  local: Bookmark?,
  remote: AbsBookmark?,
  previous: String?,
): BookmarkChange? {
  if (local == null) {
    if (remote == null) return null
    return if (previous == remote.title.orEmpty()) BookmarkChange.Delete(remote.time)
    else BookmarkChange.Receive(null, remote)
  }
  val title =
    local.title?.takeIf { it.isNotBlank() }
      ?: previous?.takeIf { it.isBlank() }
      ?: markNameAt(local)
  if (remote == null) {
    return if (previous == title) BookmarkChange.Receive(local, null)
    else BookmarkChange.Send(BookmarkRequest(secondOf(local).toDouble(), title))
  }
  return when {
    title == remote.title.orEmpty() -> BookmarkChange.Agreed(title)
    previous == null -> null
    title == previous -> BookmarkChange.Receive(local, remote)
    // product: when both sides rename the note, the local title wins.
    else -> BookmarkChange.Send(BookmarkRequest(remote.time, title))
  }
}

private fun Response<Unit>.isSuccessfulOrGone(): Boolean = isSuccessful || code() == 404

// format: the server finds a bookmark by its exact time, which other apps store with a fraction
private fun Double.asPathSegment(): String =
  if (this % 1.0 == 0.0) toLong().toString() else toString()

private fun Book.secondOf(bookmark: Bookmark): Long = bookmark.timeInBook(this) / 1000

private fun Bookmark.timeInBook(book: Book): Long =
  book.chapters.takeWhile { it.id != chapterId }.sumOf { it.duration } + time

private fun Book.bookmarkAt(bookmark: AbsBookmark): Bookmark {
  val position = positionAt((bookmark.time * 1000).toLong())
  return Bookmark(
    bookId = id,
    chapterId = position.chapterId,
    title = bookmark.title?.takeIf { it.isNotBlank() },
    time = position.positionInChapter,
    addedAt =
      if (bookmark.createdAt > 0) Instant.fromEpochMilliseconds(bookmark.createdAt)
      else Clock.System.now(),
    id = Bookmark.Id.random(),
  )
}

/**
 * format: The server needs a title, and the chapter tells most about where an untitled bookmark is.
 */
private fun Book.markNameAt(bookmark: Bookmark): String {
  val chapter = chapters.firstOrNull { it.id == bookmark.chapterId }
  return chapter?.markForPosition(bookmark.time)?.name?.takeIf { it.isNotBlank() }
    ?: chapter?.name?.takeIf { it.isNotBlank() }
    ?: name
}
