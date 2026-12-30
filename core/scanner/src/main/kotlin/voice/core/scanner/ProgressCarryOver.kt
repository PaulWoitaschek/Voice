package voice.core.scanner

import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import dev.zacsweers.metro.Inject
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.FileFingerprint
import voice.core.data.fingerprints
import voice.core.data.isStreamed
import voice.core.data.repo.BookMove
import voice.core.data.repo.ChapterRepo
import voice.core.data.repo.ScannedBookRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult

// platform: Audio files show up under a new book id when a folder's mode changes, when a folder is
// added again through another
// folder, or when a book is renamed or moved. Documents stay the same across folders, files across
// moves.
@Inject
internal class ProgressCarryOver(
  private val scannedBooks: ScannedBookRepo,
  private val currentBookStore: CurrentBookStore,
  private val playback: FileChangePlayback,
) {
  suspend fun save(
    stored: BookContent?,
    content: BookContent,
    previousBooks: PreviousBooks,
    parseResult: ChapterParseResult,
  ) {
    val move = previousBooks.of(content, parseResult.chapters)
    val replacements = parseResult.replacements
    if (replacements.isEmpty()) {
      if (move == null && (stored == null || stored.chapters == content.chapters)) {
        if (stored != content) {
          val _ = scannedBooks.save(stored, content, move, replacements)
        }
        return
      }
      // order: A split can leave the old book selected if the process stops after the database
      // write.
      if (
        move != null &&
          stored == content &&
          !previousBooks.hasActiveSource(move) &&
          currentBookStore.data.first() !in move.books
      )
        return
    }
    val affected = move?.books.orEmpty().keys + content.id
    var moved: Set<BookId>? = null
    val result =
      playback.changeFiles(affected) {
        moved = scannedBooks.save(stored, content, move, replacements)
        moved != null
      }
    if (result != FileChangeResult.Saved) {
      affected.forEach { previousBooks.skipped[it] = result }
      return
    }
    currentBookStore.followMove(moved.orEmpty(), content.id)
  }

  // order: the process can stop after Room commits and before DataStore saves the new selection
  suspend fun repairSelection(library: List<BookContent>, chapterRepo: ChapterRepo) {
    val selected = currentBookStore.data.first() ?: return
    val old = library.find { it.id == selected && !it.isActive && !it.id.isStreamed } ?: return
    val files = chapterRepo.fingerprints(old.chapters)
    val moved = library.singleOrNull {
      it.isActive &&
        !it.id.isStreamed &&
        it.addedAt == old.addedAt &&
        files != null &&
        chapterRepo.fingerprints(it.chapters) == files
    }
    currentBookStore.replaceIfCurrent(selected, moved?.id)
  }
}

private suspend fun ChapterRepo.fingerprints(ids: List<ChapterId>): List<FileFingerprint>? {
  val chapters = get(ids)
  return if (chapters.size == ids.size) chapters.fingerprints() else null
}

internal class PreviousBooks(
  library: List<BookContent>,
  scanned: Set<BookId>,
  private val chapterRepo: ChapterRepo,
) {
  val skipped = ConcurrentHashMap<BookId, FileChangeResult>()

  private val books = library.filter { it.id !in scanned }
  private val returning = library.filter { it.id in scanned }.groupBy { it.addedAt }
  private val inLibrary = library.filter { it.isActive }.map { it.id }.toSet()

  private val byDocument: Map<String, List<BookContent>> =
    this.books
      .flatMap { book -> book.chapters.map { it.documentKey() to book } }
      .groupBy(keySelector = { it.first }, valueTransform = { it.second })

  private val mutex = Mutex()
  private val claimed = mutableSetOf<ChapterId>()
  private val byPlayback = compareBy<BookContent> { it.lastPlayedAt }.thenBy { it.isActive }
  private var byFiles: Map<List<FileFingerprint>, BookContent>? = null

  fun hasActiveSource(move: BookMove): Boolean = move.books.keys.any { it in inLibrary }

  suspend fun of(content: BookContent, chapters: List<Chapter>): BookMove? = mutex.withLock {
    val isNew = content.id !in inLibrary
    val documents = sharingDocuments(content, isNew)
    val hasActiveDocuments = documents != null && hasActiveSource(documents)
    val move =
      if (isNew && !hasActiveDocuments) {
        val files = withSameFiles(chapters)
        if (documents == null || files != null && hasActiveSource(files)) files else documents
      } else documents
    // guard: only one copy can take the notes, position and selection of each file
    if (move == null || move.chapters.keys.any { it in claimed }) return@withLock null
    claimed += move.chapters.keys
    move
  }

  private fun sharingDocuments(
    content: BookContent,
    isNew: Boolean,
  ): BookMove? {
    val chapterByKey = content.chapters.associateBy { it.documentKey() }
    val books = booksFor(chapterByKey.keys)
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
        books.filter { it.id.toUri().documentKey() == bookKey }.maxWithOrNull(byPlayback)
      } else {
        null
      }
    return BookMove(
      books = books.associate { it.id to it.chapters },
      chapters = moved,
      sameBook = sameBook?.id,
    )
  }

  private fun booksFor(keys: Collection<String>): List<BookContent> =
    keys.flatMap { byDocument[it].orEmpty() }.distinctBy { it.id }

  private suspend fun withSameFiles(chapters: List<Chapter>): BookMove? {
    val files = chapters.fingerprints() ?: return null
    val book = byFiles()[files] ?: return null
    val moved = book.chapters.zip(chapters) { old, new -> old to new.id }.toMap()
    val sources = mutableMapOf(book.id to book.chapters)
    if (!book.isActive) {
      val parts = booksFor(book.chapters.map { it.documentKey() }).filter { it.isActive }
      if (parts.flatMap { it.chapters }.toSet() == moved.keys) {
        parts.associateTo(sources) { it.id to it.chapters }
      } else if (
        returning[book.addedAt].orEmpty().any { chapterRepo.fingerprints(it.chapters) == files }
      ) {
        // guard: A previous scan may have already moved this book and left its old path inactive.
        return null
      }
    }
    return BookMove(books = sources, chapters = moved, sameBook = book.id)
  }

  private suspend fun byFiles(): Map<List<FileFingerprint>, BookContent> {
    byFiles?.let {
      return it
    }
    val chapters = chapterRepo.get(books.flatMap { it.chapters }).associateBy { it.id }
    return books
      // product: of copies with the same files, the one played last wins
      .sortedWith(byPlayback)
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
