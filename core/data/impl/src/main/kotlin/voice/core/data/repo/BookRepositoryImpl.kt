package voice.core.data.repo

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.CustomMetadata
import voice.core.data.isCatalogSeries
import voice.core.data.isRemote
import voice.core.logging.api.Logger

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
public class BookRepositoryImpl(
  private val chapterRepo: ChapterRepoImpl,
  private val contentRepo: BookContentRepoImpl,
  private val customMetadataRepo: CustomMetadataRepo,
) : BookRepository {

  private var warmedUp = false
  private val built = ConcurrentHashMap<BookId, BuiltBook>()

  private suspend fun warmUp() {
    if (warmedUp) return
    contentRepo.withBooksLocked { books ->
      if (warmedUp) return@withBooksLocked
      val chapters = books.filter { it.isActive }.flatMap { it.chapters }
      chapterRepo.warmup(chapters)
      warmedUp = true
    }
  }

  override fun flow(): Flow<List<Book>> {
    return combine(contentRepo.flow(), customMetadataRepo.flow()) { contents, customs ->
      contents
        .filter { it.isActive }
        .mapNotNull { content ->
          content.book(customs[content.id] ?: CustomMetadata(content.id))
        }
    }
  }

  override suspend fun all(): List<Book> {
    return contentRepo
      .all()
      .filter { it.isActive }
      .mapNotNull { it.book(customMetadataRepo.get(it.id)) }
  }

  override fun flow(id: BookId): Flow<Book?> {
    return combine(contentRepo.flow(id), customMetadataRepo.flow(id)) { content, custom ->
        content?.book(custom)
      }
      .distinctUntilChanged()
  }

  override suspend fun get(id: BookId): Book? {
    return contentRepo.get(id)?.book(customMetadataRepo.get(id))
  }

  override suspend fun updateBook(
    id: BookId,
    update: (BookContent) -> BookContent,
  ) {
    updateBooks(setOf(id), update)
  }

  override suspend fun updateBooks(
    ids: Set<BookId>,
    update: (BookContent) -> BookContent,
  ) {
    contentRepo.updateBooks { content ->
      if (content.id in ids) update(content) else content
    }
  }

  override suspend fun updateCustomMetadata(
    id: BookId,
    update: (CustomMetadata) -> CustomMetadata,
  ) {
    contentRepo.withBooksLocked { books ->
      val content = books.find { it.id == id } ?: return@withBooksLocked
      val custom = customMetadataRepo.get(id)
      val updated = update(custom).followingFiles(content.metadata)
      if (updated != custom) {
        customMetadataRepo.put(updated)
      }
    }
  }

  private suspend fun BookContent.book(custom: CustomMetadata): Book? {
    // guard: a car can request an old media id after its owner signed out
    if (!isActive && id.isRemote) return null
    warmUp()
    val chapterVersion = chapterRepo.version
    // perf: a position save replaces one content, so the others are the same objects as before
    built[id]?.let {
      if (
        it.book.content === this && it.book.custom == custom && it.chapterVersion == chapterVersion
      ) {
        return it.book
      }
    }
    val book =
      Book(
        content = this,
        chapters =
          chapters.map { chapterId ->
            val chapter = chapterRepo.get(chapterId)
            if (chapter == null) {
              Logger.w("A book misses one of its ${chapters.size} chapters")
              return null
            }
            // guard: Play restarts at the last mark's end, one millisecond before the file ends.
            if (
              chapterId == currentChapter &&
                positionInChapter > chapter.duration &&
                status == BookCategory.CURRENT &&
                id.isCatalogSeries
            )
              chapter.copy(duration = positionInChapter + 2)
            else chapter
          },
        custom = custom,
      )
    built[id] = BuiltBook(book, chapterVersion)
    return book
  }

  private class BuiltBook(val book: Book, val chapterVersion: Int)
}
