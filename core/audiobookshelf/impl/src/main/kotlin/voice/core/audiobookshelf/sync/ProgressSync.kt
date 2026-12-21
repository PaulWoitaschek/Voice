package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlin.math.abs
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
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
import voice.core.data.BookId
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.playback.PlayerController
import voice.core.playback.RemotePosition
import voice.core.playback.RemotePositionResult
import voice.core.playback.RemoteProgress
import voice.core.playback.overlay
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

  private val mutex = Mutex()

  suspend fun syncAll(
    account: Account,
    serverProgress: List<AbsMediaProgress>,
    beforeLibrary: Boolean = false,
  ) = mutex.withLock {
    val progressByItem =
      serverProgress
        .filter { it.episodeId == null && it.libraryItemId != null }
        .associateBy { it.libraryItemId!! }
    val syncedProgress = syncedProgressStore.data.first()
    val changes = Changes()
    bookRepository.all().forEach { stale ->
      val itemId = account.itemId(stale.id) ?: return@forEach
      // guard: read right before deciding, as sending the books before can take a while
      val book = bookRepository.get(stale.id) ?: return@forEach
      val server = progressByItem[itemId]
      // guard: another length means the server replaced the files. A place set now moves when
      // the library sync brings the new files, and then looks like a place of this device.
      if (
        beforeLibrary &&
          server != null &&
          abs(server.duration * 1000 - book.duration) > POSITION_TOLERANCE_MS
      )
        return@forEach
      sync(account, book, syncedProgress[book.id.value], server, changes)
    }
    write(account, changes)
  }

  suspend fun pull(
    account: Account,
    bookId: BookId,
  ) = mutex.withLock {
    val itemId = account.itemId(bookId) ?: return@withLock
    val server =
      try {
        http.authenticatedApi(account).progress(itemId).body()
      } catch (_: IOException) {
        null
      } catch (e: SerializationException) {
        Logger.w(e, "The server answered in an unexpected way")
        null
      } ?: return@withLock
    val book = bookRepository.get(bookId) ?: return@withLock
    val changes = Changes()
    sync(account, book, syncedProgressStore.data.first()[bookId.value], server, changes)
    write(account, changes)
  }

  private suspend fun write(account: Account, changes: Changes): Unit = accountStore.withLoginLock {
    if (!accountStore.isCurrent(account)) return@withLoginLock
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
    if (changes.synced.isNotEmpty()) syncedProgressStore.updateData { it + changes.synced }
  }

  suspend fun push(
    account: Account,
    bookId: BookId,
  ): Boolean = mutex.withLock {
    if (account.itemId(bookId) == null) return@withLock true
    val book = bookRepository.get(bookId) ?: return@withLock true
    val synced = syncedProgressStore.data.first()[bookId.value]
    if (!book.movedAwayFrom(synced)) return@withLock true
    val sent =
      send(account, book, serverLastUpdate = synced?.serverLastUpdate ?: 0) ?: return@withLock false
    remember(account, bookId, sent)
    true
  }

  suspend fun markSent(account: Account, book: Book) = mutex.withLock {
    if (account.itemId(book.id) == null) return@withLock
    val previous = syncedProgressStore.data.first()[book.id.value]
    remember(
      account,
      book.id,
      book.syncedProgress(serverLastUpdate = previous?.serverLastUpdate ?: 0),
    )
  }

  private suspend fun sync(
    account: Account,
    book: Book,
    synced: SyncedProgress?,
    server: AbsMediaProgress?,
    changes: Changes,
  ) {
    val localChanged = book.movedAwayFrom(synced)
    val serverProgress = server?.let(book::progressOnServer)
    // guard: what Voice sent itself comes back with a newer time, which isn't a change of another
    // device
    val serverChanged =
      server != null &&
        serverProgress != null &&
        server.lastUpdate > (synced?.serverLastUpdate ?: -1) &&
        (synced == null || serverProgress.differsFrom(synced))
    if (
      server != null &&
        synced != null &&
        !serverChanged &&
        server.lastUpdate > synced.serverLastUpdate
    ) {
      changes.synced[book.id.value] = synced.copy(serverLastUpdate = server.lastUpdate)
    }

    when {
      serverChanged &&
        localChanged &&
        (wantsPlayback(book.id) ||
          book.content.lastPlayedAt.toEpochMilliseconds() > server.lastUpdate) -> {
        send(account, book, server.lastUpdate)?.let { changes.synced[book.id.value] = it }
      }
      serverChanged -> if (!wantsPlayback(book.id)) changes.queueImport(book, serverProgress)
      localChanged -> {
        send(account, book, synced?.serverLastUpdate ?: 0)?.let {
          changes.synced[book.id.value] = it
        }
      }
    }
  }

  private suspend fun send(
    account: Account,
    stored: Book,
    serverLastUpdate: Long,
  ): SyncedProgress? {
    val itemId = account.itemId(stored.id) ?: return null
    if (!accountStore.isCurrent(account)) return null
    // guard: while the book plays, the stored position lags behind
    val book =
      playerController
        .livePlaybackState(stored.id)
        ?.takeIf { it.wantsPlayback }
        ?.let(stored::overlay) ?: stored
    val durationSeconds = book.duration / 1000.0
    val finished = book.isFinished
    val update =
      ProgressUpdate(
        currentTime = book.position / 1000.0,
        duration = durationSeconds,
        progress =
          if (finished) 1.0 else (book.position.toDouble() / book.duration).coerceIn(0.0, 1.0),
        isFinished =
          when {
            finished -> true
            // format: told that a finished book isn't, the server starts it over, which is right
            // for a book at its start
            book.position < BOOK_START_MS -> false
            else -> null
          },
      )
    return try {
      val response = http.authenticatedApi(account).updateProgress(itemId, update)
      if (response.isSuccessful) {
        book.syncedProgress(serverLastUpdate)
      } else {
        Logger.w("Could not send the progress: HTTP ${response.code()}")
        null
      }
    } catch (_: IOException) {
      null
    }
  }

  private fun wantsPlayback(bookId: BookId): Boolean {
    return playStateManager.playState == PlayStateManager.PlayState.Playing(bookId)
  }

  private suspend fun remember(
    account: Account,
    bookId: BookId,
    progress: SyncedProgress,
  ) = accountStore.withLoginLock {
    if (!accountStore.isCurrent(account)) return@withLoginLock
    val _ = syncedProgressStore.updateData { it + (bookId.value to progress) }
  }
}

private fun Book.syncedProgress(serverLastUpdate: Long) =
  SyncedProgress(
    positionMs = position,
    finished = isFinished,
    serverLastUpdate = serverLastUpdate,
  )

private fun Book.progressOnServer(server: AbsMediaProgress): SyncedProgress {
  val serverPosition = (server.currentTime * 1000).toLong().coerceIn(0, duration)
  return SyncedProgress(
    // product: a book finished elsewhere ends up at its end here, unless it is already in its last
    // seconds
    positionMs =
      if (server.isFinished && duration - serverPosition >= FINISHED_REMAINING_MS) {
        duration
      } else {
        serverPosition
      },
    finished = server.isFinished,
    serverLastUpdate = server.lastUpdate,
  )
}

/** format: Small differences come from rounding the position to the seconds the server stores. */
private fun Book.movedAwayFrom(progress: SyncedProgress?): Boolean {
  if (progress == null) return position > 0
  return isFinished != progress.finished ||
    abs(position - progress.positionMs) > POSITION_TOLERANCE_MS
}

private fun SyncedProgress.differsFrom(other: SyncedProgress): Boolean {
  return finished != other.finished || abs(positionMs - other.positionMs) > POSITION_TOLERANCE_MS
}

private const val POSITION_TOLERANCE_MS = 1_500

private const val BOOK_START_MS = 1_000

private class Changes {
  val synced = mutableMapOf<String, SyncedProgress>()
  val imports = mutableListOf<Pair<RemotePosition, SyncedProgress>>()

  fun queueImport(book: Book, progress: SyncedProgress) {
    val position =
      if (book.movedAwayFrom(progress)) book.positionAt(progress.positionMs)
      else BookPosition(book.content.currentChapter, book.content.positionInChapter)
    imports +=
      RemotePosition(
        book = book,
        chapterId = position.chapterId,
        positionInChapter = position.positionInChapter,
        playedAt =
          maxOf(
            book.content.lastPlayedAt,
            Instant.fromEpochMilliseconds(progress.serverLastUpdate),
          ),
      ) to progress
  }
}
