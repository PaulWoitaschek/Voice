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
import voice.core.data.isRemote
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.ChapterRepo
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.walk
import voice.core.logging.api.Logger

@Inject
internal class MediaScanner(
  private val contentRepo: BookContentRepo,
  private val chapterParser: ChapterParser,
  private val bookParser: BookParser,
  private val deviceHasPermissionBug: DeviceHasStoragePermissionBug,
  private val progressCarryOver: ProgressCarryOver,
  private val chapterRepo: ChapterRepo,
  private val bookFinder: BookFinder,
) {

  suspend fun scan(folders: Map<FolderType, List<CachedDocumentFile>>) {
    val books = folders.flatMap { (folderType, files) ->
      files.flatMap { bookFinder.books(folderType, it) }
    }

    val bookIds = books.map { BookId(it.file.uri) }
    // before the books found again become active, so they can be told apart from the books still in
    // the library
    val previousBooks =
      PreviousBooks(
        library = contentRepo.all().filterNot { it.id.isRemote },
        scanned = bookIds.toSet(),
        chapterRepo = chapterRepo,
      )
    contentRepo.setAllInactiveExcept(bookIds)

    val probeFile = folders.values.flatten().findProbeFile()
    if (probeFile != null) {
      if (deviceHasPermissionBug.checkForBugAndSet(probeFile)) {
        Logger.w("Device has permission bug, aborting scan!")
        return
      }
    }

    val parallelBooks = Semaphore(5)
    coroutineScope {
      books.forEach { book ->
        launch { parallelBooks.withPermit { scan(book, previousBooks) } }
      }
    }
    nameAlbumSeries(books)
  }

  // Needs all books of a folder, so it comes after they are read. The tags and the folder come
  // first, and an album that only one book has is no series.
  private suspend fun nameAlbumSeries(books: List<FoundBook>) {
    books
      .filter { it.isFoundFile() }
      .mapNotNull { book ->
        contentRepo
          .get(BookId(book.file.uri))
          ?.takeIf { it.isActive }
          ?.let { book.folder?.uri to it }
      }
      .groupBy { (folder, content) ->
        folder to content.metadata.album?.takeIf { it.isSeriesAlbum() }
      }
      .forEach { (key, contents) ->
        val album = key.second ?: return@forEach
        if (contents.size < 2) return@forEach
        contents.forEach { (_, content) ->
          if (content.metadata.series == null) {
            contentRepo.put(content.copy(metadata = content.metadata.copy(series = album)))
          }
        }
      }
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
    val parseResult = chapterParser.parse(file)
    val chapters = parseResult.chapters
    if (chapters.isEmpty()) {
      // the folder of a book can stay behind without its audio files, like after a deletion that
      // stopped halfway
      val content = contentRepo.get(BookId(file.uri))
      if (content?.isActive == true) contentRepo.put(content.copy(isActive = false))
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

    val content = bookParser.parseAndStore(chapters, book, parseResult.firstChapterMetadata)

    val currentChapterGone = content.currentChapter !in chapterIds
    val currentChapter = if (currentChapterGone) chapterIds.first() else content.currentChapter
    val positionInChapter = if (currentChapterGone) 0 else content.positionInChapter
    val updated =
      progressCarryOver.carryOver(
        content =
          content.copy(
            chapters = chapterIds,
            currentChapter = currentChapter,
            positionInChapter = positionInChapter,
            isActive = true,
          ),
        previousBooks = previousBooks,
      )
    if (content != updated) {
      validateIntegrity(updated, chapters)
      contentRepo.put(updated)
    }
  }
}
