package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Instant
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.ProgressUpdate
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.playback.PlayerController
import voice.core.playback.RemotePosition
import voice.core.playback.RemotePositionResult
import voice.core.playback.RemoteProgress
import voice.core.playback.playstate.PlayStateManager

/**
 * product: Keeps the position of server books in step with the server. The newest position wins:
 * what was played on this device goes up, what was played on another device comes down. A position
 * that couldn't be sent stays different from the [SyncedProgress] and goes up with the next sync.
 */
@SingleIn(AppScope::class)
@Inject
internal class ProgressSync(
  private val http: AudiobookshelfHttp,
  private val bookRepository: BookRepository,
  private val syncedProgressStore: SyncedProgressStore,
  private val playStateManager: PlayStateManager,
  private val playerController: PlayerController,
  private val remoteProgress: RemoteProgress,
  private val accountStore: AccountStore,
) {

  private class BookQueue {
    val mutex = Mutex()
    var confirmedAt = 0L
  }

  private val queues = ConcurrentHashMap<String, BookQueue>()

  // order: the server can confirm the same position again while a read is in flight.
  @Volatile private var revision = 0L

  fun beginRead(): Long = revision

  private fun queue(id: String): BookQueue = queues.computeIfAbsent(id) { BookQueue() }

  suspend fun syncAll(
    account: Account,
    serverProgress: List<AbsMediaProgress>,
    beforeRead: Long,
    beforeLibrary: Boolean = false,
    pendingFiles: Set<BookId>,
  ) {
    val byItem =
      serverProgress
        .filter { it.episodeId == null && it.libraryItemId != null }
        .associateBy { it.libraryItemId!! }
    val pending = mutableMapOf<BookId, AbsMediaProgress?>()
    accountStore.withLoginLock {
      if (!accountStore.isCurrent(account)) return@withLoginLock
      val current = syncedProgressStore.data.first()
      val changes = Changes()
      for (book in bookRepository.all()) {
        if (book.id in pendingFiles) continue
        val itemId = account.itemId(book.id) ?: continue
        val server = byItem[itemId]
        val synced = current[book.id.value]
        // order: a report in flight owns this book until its reply arrives.
        val queue = queues[book.id.value]
        if (queue != null && (queue.mutex.isLocked || queue.confirmedAt > beforeRead)) {
          pending[book.id] = server
          continue
        }
        val action = book.decide(synced, server, wantsPlayback(book.id), beforeLibrary)
        when (action) {
          is ProgressAction.Send -> pending[book.id] = server
          is ProgressAction.Local -> changes.add(book, action)
        }
      }
      write(changes)
    }

    coroutineScope {
      for ((id, server) in pending) {
        launch { reconcile(account, id, beforeRead, server, beforeLibrary) }
      }
    }
  }

  suspend fun pull(account: Account, bookId: BookId) {
    val beforeRead = beginRead()
    val server = read(account, bookId) ?: return
    reconcile(account, bookId, beforeRead, server, beforeLibrary = true)
  }

  private suspend fun read(account: Account, bookId: BookId): AbsMediaProgress? {
    val itemId = account.itemId(bookId) ?: return null
    if (!accountStore.isCurrent(account)) return null
    return try {
      http.authenticatedApi(account).progress(itemId).body()
    } catch (_: IOException) {
      null
    } catch (e: SerializationException) {
      Logger.w(e, "The server answered in an unexpected way")
      null
    }
  }

  private suspend fun reconcile(
    account: Account,
    id: BookId,
    beforeRead: Long,
    server: AbsMediaProgress?,
    beforeLibrary: Boolean,
  ) {
    val _ =
      withBook(account, id) { synced ->
        // order: a reply can predate a rewind that the server has already confirmed.
        val latest =
          if (queue(id.value).confirmedAt > beforeRead) read(account, id) ?: return@withBook
          else server
        val book = bookRepository.get(id) ?: return@withBook
        val action = book.decide(synced, latest, wantsPlayback(id), beforeLibrary)
        when (action) {
          is ProgressAction.Send ->
            send(account, book.id, action.previous)?.let { remember(account, id, it) }
          is ProgressAction.Local -> {
            val changes = Changes()
            changes.add(book, action)
            accountStore.withLoginLock {
              if (accountStore.isCurrent(account)) write(changes)
            }
          }
        }
      }
  }

  private suspend fun write(changes: Changes) {
    val results = remoteProgress.apply(changes.imports.map { it.first })
    for ((position, progress) in changes.imports) {
      val id = position.book.id
      when (results.getValue(id)) {
        RemotePositionResult.Applied,
        RemotePositionResult.AlreadyCurrent -> changes.synced[id.value] = progress
        RemotePositionResult.LocalChange,
        RemotePositionResult.Retry -> Unit
      }
    }
    confirm(changes.synced)
  }

  private suspend fun confirm(changes: Map<String, SyncedProgress>) {
    if (changes.isEmpty()) return
    val _ = syncedProgressStore.updateData { it + changes }
    revision++
    for (id in changes.keys) queue(id).confirmedAt = revision
  }

  private suspend fun <T> withBook(
    account: Account,
    id: BookId,
    action: suspend (SyncedProgress?) -> T,
  ): T? {
    if (account.itemId(id) == null) return null
    return queue(id.value).mutex.withLock {
      // order: wait for a batch import before reading the book.
      val current =
        accountStore.withLoginLock {
          if (accountStore.isCurrent(account)) syncedProgressStore.data.first() else null
        } ?: return@withLock null
      action(current[id.value])
    }
  }

  suspend fun push(account: Account, bookId: BookId): Boolean =
    withBook(account, bookId) { synced ->
      val book = bookRepository.get(bookId) ?: return@withBook true
      if (!book.movedAwayFrom(synced)) return@withBook true
      val sent = send(account, bookId, synced) ?: return@withBook false
      remember(account, bookId, sent)
      true
    } ?: true

  suspend fun report(account: Account, bookId: BookId, send: suspend (Book) -> Boolean) {
    val reported =
      withBook(account, bookId) { synced ->
        val book = savedBook(bookId) ?: return@withBook true
        if (!accountStore.isCurrent(account)) return@withBook true
        if (!send(book)) return@withBook false
        val needsStatus =
          book.content.status == BookCategory.FINISHED ||
            book.mayAutoFinish ||
            synced?.finished == true
        val confirmed = !needsStatus || (1..2).any { updateStatus(account, book, reopen = true) }
        val progress = if (confirmed) book.syncedProgress(synced?.serverLastUpdate ?: 0) else null
        remember(account, bookId, progress)
        true
      }
    if (reported == false) {
      val _ = push(account, bookId)
    }
  }

  private suspend fun savedBook(id: BookId): Book? {
    // order: A restart can undo a seek if the server confirms the position before Voice saves it.
    playerController.savePositionForSync(id)
    return bookRepository.get(id)
  }

  private suspend fun send(
    account: Account,
    bookId: BookId,
    previous: SyncedProgress?,
  ): SyncedProgress? {
    val book = savedBook(bookId) ?: return null
    val reopen =
      book.mayAutoFinish || (previous?.finished == true && previous.positionMs == book.position)
    if (!updateStatus(account, book, reopen)) return null
    return book.syncedProgress(previous?.serverLastUpdate ?: 0)
  }

  private suspend fun updateStatus(account: Account, book: Book, reopen: Boolean): Boolean {
    val itemId = account.itemId(book.id) ?: return false
    if (!accountStore.isCurrent(account)) return false
    val durationSeconds = book.duration / 1000.0
    val finished = book.content.status == BookCategory.FINISHED
    val update =
      ProgressUpdate(
        currentTime = book.position / 1000.0,
        duration = durationSeconds,
        progress =
          if (finished) 1.0 else (book.position.toDouble() / book.duration).coerceIn(0.0, 1.0),
        // format: A changed time makes the server recompute completion, even with an explicit flag.
        markAsFinishedTimeRemaining = if (finished) durationSeconds + 1 else 0.0,
        isFinished =
          when {
            finished -> true
            book.position == 0L -> false
            else -> null
          },
      )
    return try {
      val api = http.authenticatedApi(account)
      val response =
        if (reopen && update.isFinished == null) {
          // format: Clearing a finish resets the server position to zero.
          val restore = update.copy(libraryItemId = itemId)
          val reset = restore.copy(isFinished = false, currentTime = 0.0, progress = 0.0)
          api.updateProgressBatch(listOf(reset, restore))
        } else api.updateProgress(itemId, update)
      if (!response.isSuccessful) Logger.w("Could not send the progress: HTTP ${response.code()}")
      response.isSuccessful
    } catch (_: IOException) {
      false
    }
  }

  private fun wantsPlayback(bookId: BookId): Boolean {
    return playStateManager.playState == PlayStateManager.PlayState.Playing(bookId)
  }

  private suspend fun remember(
    account: Account,
    bookId: BookId,
    progress: SyncedProgress?,
  ) = accountStore.withLoginLock {
    if (!accountStore.isCurrent(account)) return@withLoginLock
    if (progress != null) {
      confirm(mapOf(bookId.value to progress))
    } else {
      // guard: A previous confirmation within the tolerance would suppress the next upload.
      val _ = syncedProgressStore.updateData { it - bookId.value }
      queue(bookId.value).confirmedAt = ++revision
    }
  }
}

// format: The server can finish a book during a session in the last ten seconds.
private val Book.mayAutoFinish: Boolean
  get() = duration - position < 10_000

private fun Book.syncedProgress(serverLastUpdate: Long) =
  SyncedProgress(
    positionMs = position,
    finished = content.status == BookCategory.FINISHED,
    currentAtStart = content.status == BookCategory.CURRENT && position == 0L,
    serverLastUpdate = serverLastUpdate,
  )

private class Changes {
  val synced = mutableMapOf<String, SyncedProgress>()
  val imports = mutableListOf<Pair<RemotePosition, SyncedProgress>>()

  fun add(book: Book, action: ProgressAction.Local) {
    when (action) {
      is ProgressAction.Import -> queueImport(book, action.progress)
      is ProgressAction.Confirm -> synced[book.id.value] = action.progress
      ProgressAction.Keep -> Unit
    }
  }

  private fun queueImport(book: Book, progress: SyncedProgress) {
    val position =
      if (book.movedAwayFrom(progress)) book.positionAt(progress.positionMs)
      else BookPosition(book.content.currentChapter, book.content.positionInChapter)
    imports +=
      RemotePosition(
        book = book,
        chapterId = position.chapterId,
        positionInChapter = position.positionInChapter,
        status = progress.status,
        playedAt =
          maxOf(
            book.content.lastPlayedAt,
            Instant.fromEpochMilliseconds(progress.serverLastUpdate),
          ),
      ) to progress
  }
}
