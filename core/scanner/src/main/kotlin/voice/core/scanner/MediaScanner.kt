package voice.core.scanner

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import voice.core.data.BookId
import voice.core.data.fitIntoOneBook
import voice.core.data.folders.FolderType
import voice.core.data.isAudioFile
import voice.core.data.isStreamed
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ChapterRepo
import voice.core.data.repo.withFiles
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.walk
import voice.core.logging.api.Logger
import voice.core.playback.FileChangeResult

@Inject
internal class MediaScanner(
  private val contentRepo: BookContentRepo,
  private val bookRepo: BookRepository,
  private val chapterParser: ChapterParser,
  private val bookParser: BookParser,
  private val deviceHasPermissionBug: DeviceHasStoragePermissionBug,
  private val progressCarryOver: ProgressCarryOver,
  private val chapterRepo: ChapterRepo,
  private val bookFinder: BookFinder,
) {

  suspend fun scan(folders: Map<FolderType, List<CachedDocumentFile>>): Set<BookId> {
    val books = folders.flatMap { (folderType, files) ->
      files.flatMap { bookFinder.books(folderType, it) }
    }

    val bookIds = books.map { BookId(it.file.uri) }
    // order: before the books found again become active, so they can be told apart from the books
    // still in the library
    val previousBooks =
      PreviousBooks(
        library = contentRepo.all().filterNot { it.id.isStreamed },
        scanned = bookIds.toSet(),
        chapterRepo = chapterRepo,
      )

    val probeFile = folders.values.flatten().findProbeFile()
    if (probeFile != null) {
      if (deviceHasPermissionBug.checkForBugAndSet(probeFile)) {
        Logger.w("Device has permission bug, aborting scan!")
        return emptySet()
      }
    }

    val parallelBooks = Semaphore(5)
    coroutineScope {
      books.forEach { book ->
        launch { parallelBooks.withPermit { scan(book, previousBooks) } }
      }
    }
    contentRepo.setAllInactiveExcept(bookIds + previousBooks.skipped.keys)
    progressCarryOver.repairSelection(contentRepo.all(), chapterRepo)
    return previousBooks.skipped.filterValues { it == FileChangeResult.Deferred }.keys
  }

  private fun List<CachedDocumentFile>.findProbeFile(): CachedDocumentFile? {
    return asSequence()
      .flatMap { it.walk() }
      .firstOrNull { child ->
        child.isAudioFile() && child.uri.authority == "com.android.externalstorage.documents"
      }
  }

  private suspend fun scan(
    book: FoundBook,
    previousBooks: PreviousBooks,
  ) {
    val file = book.file
    val id = BookId(file.uri)
    val parseResult = chapterParser.parse(file)
    val chapters = parseResult.chapters
    if (chapters.isEmpty()) {
      // guard: the folder of a book can stay behind without its audio files, like after a deletion
      // that stopped halfway
      bookRepo.updateBook(id) { it.copy(isActive = false) }
      return
    }
    val chapterIds = chapters.map { it.id }
    if (!chapterIds.fitIntoOneBook()) {
      Logger.nonFatal(
        IllegalStateException(
          "Skipping a book with ${chapters.size} chapters, too many for one book",
        ),
      )
      return
    }

    val stored = contentRepo.get(id)
    val content =
      if (stored == null) {
        bookParser.parse(chapters, book, parseResult.firstChapterMetadata)
      } else {
        val metadata =
          bookParser.updatedMetadata(stored, chapters, book, parseResult.firstChapterMetadata)
        stored.withFiles(chapterIds, metadata) { chapterRepo.get(it)?.duration }
      }
    validateIntegrity(content, chapters)
    progressCarryOver.save(stored, content, previousBooks, parseResult)
  }
}
