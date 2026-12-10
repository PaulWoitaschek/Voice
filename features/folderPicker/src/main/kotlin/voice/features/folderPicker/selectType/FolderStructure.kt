package voice.features.folderPicker.selectType

import voice.core.data.audioFileCount
import voice.core.data.isAudioFile
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.nameWithoutExtension
import voice.core.scanner.findBooks
import voice.core.scanner.guessContent

internal fun CachedDocumentFile.guessFolderMode(): FolderMode {
  val folders = audioFolders()
  if (folders.isNotEmpty() && folders.all { it.isPartFolder() }) {
    return FolderMode.SingleBook
  }
  val (wholeBooks, looseChapters) =
    children.filter { it.isAudioFile() }.partition { it.looksLikeWholeBook() }
  if (looseChapters.size > folders.size + wholeBooks.size) {
    return FolderMode.SingleBook
  }
  val authorFolders = folders.count { it.looksLikeAuthor() }
  return if (authorFolders * 2 > folders.size) FolderMode.Authors else FolderMode.Audiobooks
}

/**
 * mirror: The books Voice finds in this folder in the given [mode]. This mirrors what the scanner
 * does.
 */
internal fun CachedDocumentFile.books(mode: FolderMode): List<FolderBook> {
  return when (mode) {
    FolderMode.SingleBook -> listOf(toFolderBook(author = null))
    FolderMode.Audiobooks -> children.map { it.toFolderBook(author = null) }
    FolderMode.Authors ->
      children.flatMap { author ->
        if (author.isFile) {
          listOf(author.toFolderBook(author = null))
        } else {
          val authorName = author.nameWithoutExtension()
          author.children.map { it.toFolderBook(author = authorName) }
        }
      }
  }.filter { it.book.fileCount > 0 }
}

internal fun CachedDocumentFile.findsOtherBooks(): Boolean {
  val found = findBooks { it.guessContent() }.map { it.file.uri }.toSet()
  return found != books(guessFolderMode()).map { it.file.uri }.toSet()
}

internal class FolderBook(
  val file: CachedDocumentFile,
  val book: SelectFolderTypeViewState.Book,
)

private fun CachedDocumentFile.toFolderBook(author: String?): FolderBook {
  val (parts, books) = audioFolders().partition { it.isPartFolder() }
  return FolderBook(
    file = this,
    book =
      SelectFolderTypeViewState.Book(
        name = nameWithoutExtension(),
        author = author,
        fileCount = audioFileCount(),
        partCount = parts.size,
        // product: a single sub folder is often just bonus material
        possibleBookCount = books.size.takeIf { it > 1 } ?: 0,
      ),
  )
}

private fun CachedDocumentFile.audioFolders(): List<CachedDocumentFile> {
  return children.filter { it.isDirectory && it.audioFileCount() > 0 }
}

private fun CachedDocumentFile.looksLikeAuthor(): Boolean {
  return children.none { it.isAudioFile() } && audioFolders().any { !it.isPartFolder() }
}

private fun CachedDocumentFile.looksLikeWholeBook(): Boolean {
  return name.orEmpty().endsWith(".m4b", ignoreCase = true) || length > WHOLE_BOOK_MIN_BYTES
}

private fun CachedDocumentFile.isPartFolder(): Boolean =
  partFolderName.matches(name.orEmpty().trim())

// format: "CD 1", "Disc 02", "My Book - CD2", "Part 3", "Teil 1", "Vol. 2" or just "01"
private val partFolderName =
  Regex(
    """(?i)^((.*[\s._-])?(cd|disc|disk|tape|side)|part|teil|vol\.?|volume)?[\s._-]*\d{1,3}$""",
  )

private const val WHOLE_BOOK_MIN_BYTES = 200_000_000L
