package voice.core.scanner

import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.FileFingerprint
import voice.core.data.fingerprints
import voice.core.data.repo.BookMove
import voice.core.data.repo.ChapterRepo
import voice.core.data.repo.ScannedBookRepo
import voice.core.data.store.CurrentBookStore

// platform: Audio files show up under a new book id when a folder's mode changes, when a folder is
// added again through another
// folder, or when a book is renamed or moved. Documents stay the same across folders, files across
// moves.
@Inject
internal class ProgressCarryOver(
  private val scannedBooks: ScannedBookRepo,
  private val currentBookStore: CurrentBookStore,
) {
  suspend fun save(
    stored: BookContent?,
    content: BookContent,
    previousBooks: PreviousBooks,
  ) {
    val move = previousBooks.of(content)
    if (move == null && stored == content) return
    val movedIds = scannedBooks.save(stored, content, move)
    if (movedIds.isEmpty()) return
    currentBookStore.updateData { current ->
      if (current in movedIds) content.id else current
    }
  }
}

internal class PreviousBooks(
  library: List<BookContent>,
  scanned: Set<BookId>,
  private val chapterRepo: ChapterRepo,
) {

  private val books = library.filter { it.id !in scanned }
  private val inLibrary = library.filter { it.isActive }.map { it.id }.toSet()

  private val byDocument: Map<String, List<BookContent>> =
    this.books
      .flatMap { book -> book.chapters.map { it.documentKey() to book } }
      .groupBy(keySelector = { it.first }, valueTransform = { it.second })

  private val mutex = Mutex()
  private var byFiles: Map<List<FileFingerprint>, BookContent>? = null

  suspend fun of(content: BookContent): BookMove? = mutex.withLock {
    val isNew = content.id !in inLibrary
    sharingDocuments(content, isNew)
      // guard: a book that was in the library already is a copy, not the one that moved
      ?: if (isNew) withSameFiles(content.chapters) else null
  }

  private fun sharingDocuments(
    content: BookContent,
    isNew: Boolean,
  ): BookMove? {
    val chapterByKey = content.chapters.associateBy { it.documentKey() }
    val books = chapterByKey.keys.flatMap { byDocument[it].orEmpty() }.distinctBy { it.id }
    if (books.isEmpty()) return null
    val moved =
      books
        .flatMap { it.chapters }
        .mapNotNull { chapter -> chapterByKey[chapter.documentKey()]?.let { chapter to it } }
        .toMap()
    // product: a split up book gets its names from its files, and a book that was in the library
    // already keeps its own
    val bookKey = content.id.toUri().documentKey()
    val sameBook =
      if (isNew) {
        books.filter { it.id.toUri().documentKey() == bookKey }.maxByOrNull { it.lastPlayedAt }
      } else {
        null
      }
    return BookMove(
      books = books.associate { it.id to it.chapters },
      chapters = moved,
      sameBook = sameBook?.id,
    )
  }

  private suspend fun withSameFiles(chapters: List<ChapterId>): BookMove? {
    val stored = chapterRepo.get(chapters)
    if (stored.size != chapters.size) return null
    val files = stored.fingerprints() ?: return null
    val book = byFiles()[files] ?: return null
    return BookMove(
      books = mapOf(book.id to book.chapters),
      chapters = book.chapters.zip(chapters).toMap(),
      sameBook = book.id,
    )
  }

  private suspend fun byFiles(): Map<List<FileFingerprint>, BookContent> {
    byFiles?.let {
      return it
    }
    val chapters = chapterRepo.get(books.flatMap { it.chapters }).associateBy { it.id }
    return books
      // product: of copies with the same files, the one played last wins
      .sortedBy { it.lastPlayedAt }
      .mapNotNull { book ->
        val files = book.chapters.map { chapters[it] ?: return@mapNotNull null }.fingerprints()
        files?.let { it to book }
      }
      .toMap()
      .also { byFiles = it }
  }
}

private fun ChapterId.documentKey(): String = value.toUri().documentKey()

// platform: the same document opened through another folder has another uri
internal fun Uri.documentKey(): String {
  if (scheme != "content") return toString()
  return try {
    "$authority:${DocumentsContract.getDocumentId(this)}"
  } catch (_: IllegalArgumentException) {
    toString()
  }
}
