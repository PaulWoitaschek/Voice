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
import kotlin.uuid.Uuid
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
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.DocumentFileWithUri
import voice.core.data.folders.FolderType
import voice.core.data.repo.BookRepository
import voice.core.data.repo.BookmarkRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.RemotePosition
import voice.core.playback.RemoteProgress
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
  private val remoteProgress: RemoteProgress,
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
    val bookmarks = bookmarkRepo.flow().first()
    val byChapter = bookmarks.groupBy { it.chapterId }
    val byId by lazy { bookmarks.associateBy { it.id.value } }
    // guard: writing without its own file would lose the times in it, so the folder waits for the
    // next sync
    val files = syncFiles.read(folder) ?: return
    val ownFile = files[ownFileName]
    val own = ownFile?.books.orEmpty()
    val others = (files - ownFileName).values
    val now = clock.now().toEpochMilliseconds()
    val synced = mutableMapOf<String, SyncedBook>()
    val positions = mutableListOf<RemotePosition>()
    val changed = mutableMapOf<String, List<Book>>()
    var bookmarksChanged = false
    for ((key, copies) in books.groupBy({ it.key }, { it.book })) {
      val mine =
        copies.toSyncedBook(byChapter, own[key], ownFileExists = ownFile != null, now = now)
      val newest =
        others
          .mapNotNull { it.books[key] }
          .fold(mine) { local, other ->
            // guard: A bookmark we cannot import would look deleted when we read back the book.
            val valid =
              other.bookmarks.filter { (id, bookmark) ->
                bookmark.file in copies.first().chapters.indices &&
                  (id in mine.bookmarks || id !in byId)
              }
            local.with(other.copy(bookmarks = valid))
          }
      if (newest == mine) {
        synced[key] = mine.withoutFilesNames(copies)
        continue
      }
      if (newest.metadataChanged(mine)) {
        for (copy in copies) {
          bookRepository.updateCustomMetadata(copy.id) { it.merge(copy.custom, mine, newest) }
        }
      }
      if (newest.bookmarks != mine.bookmarks) {
        takeOverBookmarks(copies, mine, newest, byId)
        bookmarksChanged = true
      }
      val place = newest.place
      if (place != null && place != mine.place) {
        copies.mapNotNullTo(positions) { it.positionFrom(place) }
      }
      changed[key] = copies
      synced[key] = newest
    }
    if (positions.isNotEmpty()) {
      val _ = remoteProgress.apply(positions)
    }
    // guard: A local change can prevent an import. Only share what Voice saved.
    val savedBookmarks =
      if (bookmarksChanged) bookmarkRepo.flow().first().groupBy { it.chapterId } else byChapter
    for ((key, copies) in changed) {
      val saved = copies.mapNotNull { copy ->
        bookRepository.get(copy.id)?.takeIf {
          it.content.isActive && it.content.chapters == copy.content.chapters
        }
      }
      if (saved.size != copies.size) {
        val _ = synced.remove(key)
        continue
      }
      synced[key] =
        saved
          .toSyncedBook(savedBookmarks, synced.getValue(key), ownFileExists = true, now = now)
          .withoutFilesNames(saved)
    }
    // guard: books that are missing for now, like on an SD card that's out, keep their entry
    val file = SyncFile((own + synced).filterValues { it != SyncedBook() })
    // product: a folder without a book that was played, edited, hidden or bookmarked gets no .voice
    // folder
    if (file != (ownFile ?: SyncFile(emptyMap()))) {
      syncFiles.write(folder, ownFileName, file)
    }
  }

  private suspend fun takeOverBookmarks(
    copies: List<Book>,
    mine: SyncedBook,
    newest: SyncedBook,
    byId: Map<Uuid, Bookmark>,
  ) {
    (mine.bookmarks.keys - newest.bookmarks.keys).forEach { id ->
      val _ = bookmarkRepo.replaceBookmark(byId.getValue(id), null)
    }
    val book = copies.maxBy { it.content.lastPlayedAt }
    newest.bookmarks.forEach { (id, bookmark) ->
      // guard: saving a bookmark that didn't change would start another sync, and if writing fails,
      // another after that
      if (mine.bookmarks[id]?.copy(changedAt = bookmark.changedAt) == bookmark) return@forEach
      val chapter = book.chapters.getOrNull(bookmark.file) ?: return@forEach
      val replacement =
        Bookmark(
          bookId = book.id,
          chapterId = chapter.id,
          title = bookmark.title,
          time = bookmark.time.coerceIn(0, chapter.duration),
          addedAt = Instant.fromEpochMilliseconds(bookmark.addedAt),
          id = Bookmark.Id(id),
          kind = bookmark.kind,
        )
      val expected = if (id in mine.bookmarks) byId.getValue(id) else null
      val _ = bookmarkRepo.replaceBookmark(expected, replacement)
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
