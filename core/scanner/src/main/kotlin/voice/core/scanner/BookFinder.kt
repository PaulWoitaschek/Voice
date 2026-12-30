package voice.core.scanner

import android.net.Uri
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import voice.core.data.audioFileCount
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.data.isAudioFile
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.nameWithoutExtension
import voice.core.documentfile.walk

public data class FoundBook(
  val file: CachedDocumentFile,
  val folder: CachedDocumentFile? = null,
  val author: String? = null,
  val series: String? = null,
  val part: String? = null,
)

@Inject
public class BookFinder(private val contents: FolderContentStore) {

  internal suspend fun books(
    type: FolderType,
    folder: CachedDocumentFile,
  ): List<FoundBook> {
    val candidates =
      when (type) {
        FolderType.SingleFile,
        FolderType.SingleFolder -> return listOf(FoundBook(folder))
        FolderType.Root -> folder.children
        FolderType.Author ->
          folder.children.flatMap { author ->
            if (author.isFile) listOf(author) else author.children
          }
        FolderType.Auto -> return find(folder)
      }
    return candidates.filter { it.walk().any { file -> file.isAudioFile() } }.map { FoundBook(it) }
  }

  public suspend fun find(folder: CachedDocumentFile): List<FoundBook> {
    val stored = contents.data.first()
    val guessed = mutableMapOf<Uri, FolderContent>()
    val books = folder.findBooks {
      stored[it.uri] ?: guessed.getOrPut(it.uri) { it.guessContent() }
    }
    if (guessed.isNotEmpty()) {
      val _ = contents.updateData { guessed + it }
    }
    return books
  }
}

// product: no guess for a folder without audio files, so Voice guesses once its files are there
public fun CachedDocumentFile.findBooks(
  contentOf: (CachedDocumentFile) -> FolderContent,
): List<FoundBook> {
  return when {
    audioFileCount() == 0 -> emptyList()
    contentOf(this) == FolderContent.Book -> listOf(FoundBook(this))
    // product: the added folder is mostly named Audiobooks, so it is never an author or a series
    else -> booksInside(contentOf, isAdded = true, around = null)
  }
}

private fun CachedDocumentFile.booksInside(
  contentOf: (CachedDocumentFile) -> FolderContent,
  isAdded: Boolean,
  around: String?,
): List<FoundBook> {
  val (bookFolders, foldersWithBooks) =
    audioFolders().partition { contentOf(it) == FolderContent.Book }
  val books = children.filter { it.isAudioFile() } + bookFolders
  val name = nameWithoutExtension().takeUnless { isAdded }
  val isSeries = name != null && books.count { it.seriesPart() != null } * 2 > books.size
  return books.map { book ->
    FoundBook(
      file = book,
      folder = this,
      author = if (isSeries) around else name,
      series = name.takeIf { isSeries },
      part = if (isSeries) book.seriesPart() else null,
    )
  } + foldersWithBooks.flatMap { it.booksInside(contentOf, isAdded = false, around = name) }
}

public fun CachedDocumentFile.guessContent(): FolderContent {
  val folders = audioFolders()
  val files = children.filter { it.isAudioFile() }
  val wholeBooks = files.count { it.looksLikeWholeBook() }
  val isBook =
    folders.isNotEmpty() && folders.all { it.isDisc() } ||
      files.size - wholeBooks > folders.size + wholeBooks
  return if (isBook) FolderContent.Book else FolderContent.Books
}

public fun CachedDocumentFile.bookCandidates(): List<CachedDocumentFile> {
  return children.filter { it.isAudioFile() } + audioFolders()
}

// product: one folder is enough, so each join can be undone
public fun CachedDocumentFile.canSplit(): Boolean {
  return audioFolders().isNotEmpty() || children.count { it.isAudioFile() } > 1
}

private fun CachedDocumentFile.audioFolders(): List<CachedDocumentFile> {
  return children.filter { it.isDirectory && it.audioFileCount() > 0 }
}

private fun CachedDocumentFile.seriesPart(): String? {
  val number = firstNumber.find(nameWithoutExtension())?.value ?: return null
  return number.trimStart('0').ifEmpty { "0" }
}

private val firstNumber = Regex("""\d+""")

private fun CachedDocumentFile.looksLikeWholeBook(): Boolean {
  return name.orEmpty().endsWith(".m4b", ignoreCase = true) || length > 200_000_000L
}

private fun CachedDocumentFile.isDisc(): Boolean = discName.matches(name.orEmpty().trim())

private val discName =
  Regex(
    """(?i)^(((.*[\s._-])?(cd|disc|disk|tape|side)|part|teil|vol\.?|volume)?[\s._-]*\d{1,3}|(cd|disc|disk)[\s._-]*\d{1,3}\D.*)$""",
  )
