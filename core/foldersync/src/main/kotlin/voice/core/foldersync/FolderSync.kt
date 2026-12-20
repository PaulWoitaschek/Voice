package voice.core.foldersync

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.Bookmark
import voice.core.data.CustomMetadata
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.DocumentFileWithUri
import voice.core.data.folders.FolderType
import voice.core.data.repo.BookRepository
import voice.core.data.repo.BookmarkRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.PlayerController
import voice.core.playback.RemoteSeek
import voice.core.playback.playstate.PlayStateManager
import voice.core.scanner.MediaScanTrigger

@SingleIn(AppScope::class)
@Inject
public class FolderSync
internal constructor(
  private val context: Context,
  private val syncFiles: SyncFiles,
  private val audiobookFolders: AudiobookFolders,
  private val bookRepository: BookRepository,
  private val bookmarkRepo: BookmarkRepo,
  private val playerController: PlayerController,
  private val playStateManager: PlayStateManager,
  private val mediaScanTrigger: MediaScanTrigger,
  private val currentBookStore: CurrentBookStore,
  private val clock: Clock,
  dispatcherProvider: DispatcherProvider,
) {

  private val scope = CoroutineScope(SupervisorJob() + dispatcherProvider.io)

  // guard: two syncs at once could both move the same book and add the jump to its history twice
  private val lock = Mutex()
  private var started = false

  internal val ownFileName by lazy { "sync-${deviceId()}.json" }

  internal fun start() {
    if (started) return
    started = true
    scope.launch { syncChanges() }
  }

  internal fun requestSync() {
    scope.launch { sync() }
  }

  @OptIn(FlowPreview::class)
  private suspend fun syncChanges() {
    combine(
        audiobookFolders.all(),
        bookRepository.flow(),
        bookmarkRepo.flow(),
        // guard: so a book becomes the current one once the scan is done
        mediaScanTrigger.scannerActive,
      ) { _, _, _, _ ->
      }
      .debounce(3.seconds)
      .collect { sync() }
  }

  internal suspend fun sync() {
    lock.withLock {
      audiobookFolders.all().first().uris().forEach { syncFolder(it) }
      // guard: mid-scan, the book played last may not be in the library yet
      if (!mediaScanTrigger.scannerActive.first()) continueBookPlayedLast()
    }
  }

  // product: the current book isn't synced, so a new phone, or one whose Voice data was cleared,
  // would have nothing to continue
  private suspend fun continueBookPlayedLast() {
    if (currentBookStore.data.first() != null) return
    val book =
      bookRepository
        .all()
        .filter { it.content.lastPlayedAt != Instant.fromEpochMilliseconds(0) }
        .maxByOrNull { it.content.lastPlayedAt } ?: return
    currentBookStore.updateData { it ?: book.id }
  }

  private suspend fun syncFolder(folder: Uri) {
    // guard: without a file of its own, the files of the other devices would undo the renames and
    // deletions made here
    if (!syncFiles.canWrite(folder)) return
    val books = bookRepository.all().keyedIn(folder)
    if (books.isEmpty()) return
    val bookmarks = bookmarkRepo.flow().first().groupBy { it.chapterId }
    // guard: writing without its own file would lose the times in it, so the folder waits for the
    // next sync
    val files = syncFiles.read(folder) ?: return
    val ownFile = files[ownFileName]
    val own = ownFile?.books.orEmpty()
    val others = (files - ownFileName).values
    val now = clock.now().toEpochMilliseconds()
    val synced =
      books.groupBy(keySelector = { it.key }, valueTransform = { it.book }).mapValues {
        (key, copies) ->
        val mine =
          copies.toSyncedBook(bookmarks, own[key], ownFileExists = ownFile != null, now = now)
        val newest = others.mapNotNull { it.books[key] }.fold(mine, SyncedBook::with)
        // order: before writing, so if Voice stops in between, the next sync sends back what it
        // took, not what it replaced
        takeOver(copies, mine, newest).withoutFilesNames(copies)
      }
    // guard: books that are missing for now, like on an SD card that's out, keep their entry
    val file = SyncFile((own + synced).filterValues { it != SyncedBook() })
    // product: a folder without a book that was played, edited, hidden or bookmarked gets no .voice
    // folder
    if (file != (ownFile ?: SyncFile(emptyMap()))) {
      syncFiles.write(folder, ownFileName, file)
    }
  }

  private suspend fun takeOver(
    copies: List<Book>,
    mine: SyncedBook,
    newest: SyncedBook,
  ): SyncedBook {
    copies.takeOverText(mine.name, newest.name) { custom, name -> custom.copy(name = name) }
    copies.takeOverText(mine.author, newest.author) { custom, author ->
      custom.copy(author = author)
    }
    copies.takeOverText(mine.series, newest.series) { custom, series ->
      custom.copy(series = series)
    }
    copies.takeOverText(mine.part, newest.part) { custom, part -> custom.copy(part = part) }
    val hidden = newest.hidden
    if (hidden != null && hidden != mine.hidden) {
      copies.forEach { copy ->
        bookRepository.updateCustomMetadata(copy.id) { it.copy(hidden = hidden.value) }
      }
    }
    (mine.bookmarks.keys - newest.bookmarks.keys).forEach {
      bookmarkRepo.deleteBookmark(Bookmark.Id(it))
    }
    val book = copies.maxBy { it.content.lastPlayedAt }
    newest.bookmarks.forEach { (id, bookmark) ->
      // guard: saving a bookmark that didn't change would start another sync, and if writing fails,
      // another after that
      if (mine.bookmarks[id]?.copy(changedAt = bookmark.changedAt) == bookmark) return@forEach
      val chapter = book.chapters.getOrNull(bookmark.file) ?: return@forEach
      bookmarkRepo.addBookmark(
        Bookmark(
          bookId = book.id,
          chapterId = chapter.id,
          title = bookmark.title,
          time = bookmark.time.coerceIn(0, chapter.duration),
          addedAt = Instant.fromEpochMilliseconds(bookmark.addedAt),
          id = Bookmark.Id(id),
          kind = bookmark.kind,
        ),
      )
    }
    val place = newest.place
    if (place == null || place == mine.place) return newest
    copies.forEach { takeOver(it, place) }
    // guard: a local command may have prevented the jump
    val saved =
      copies.mapNotNull { bookRepository.get(it.id)?.content?.place() }.maxByOrNull { it.playedAt }
    return newest.copy(place = saved)
  }

  private suspend fun List<Book>.takeOverText(
    mine: SyncedText?,
    newest: SyncedText?,
    update: (CustomMetadata, String?) -> CustomMetadata,
  ) {
    if (newest != null && newest != mine) {
      forEach { copy ->
        bookRepository.updateCustomMetadata(copy.id) { update(it, newest.value) }
      }
    }
  }

  internal suspend fun takeOver(
    book: Book,
    remote: SyncedPlace,
  ) {
    val position = book.positionFrom(remote) ?: return
    val current = bookRepository.get(book.id)?.content ?: return
    if (
      !playStateManager.canApplyRemotePosition(book.content, current) ||
        current.playbackSpeed != book.content.playbackSpeed
    )
      return
    // guard: the player fails on a speed of 0 or less, and would again every time it loads the book
    val speed = remote.speed.takeIf { it > 0 }
    val seek =
      playerController.applyRemotePosition(
        book,
        position.positionInChapter,
        position.chapterId,
        speed,
      )
    if (seek == RemoteSeek.Rejected) return
    bookRepository.updateBook(book.id) {
      when {
        it.playbackSpeed != book.content.playbackSpeed -> it
        playStateManager.canApplyRemotePosition(book.content, it) ->
          it.copy(
            currentChapter = position.chapterId,
            positionInChapter = position.positionInChapter,
            lastPlayedAt = position.playedAt,
            playbackSpeed = speed ?: it.playbackSpeed,
          )
        // order: PositionUpdater can save the jump before the folder sync saves its speed.
        seek == RemoteSeek.Applied && speed != null && it.chapters == book.content.chapters ->
          it.copy(playbackSpeed = speed)
        else -> it
      }
    }
  }

  // platform: not backed up, so a phone restored from a backup counts as another device
  private fun deviceId(): String {
    val file = File(context.noBackupFilesDir, "folderSyncDeviceId")
    return file.takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }
      ?: UUID.randomUUID().toString().also { file.writeText(it) }
  }
}

private fun Map<FolderType, List<DocumentFileWithUri>>.uris(): List<Uri> =
  values.flatten().map { it.uri }
