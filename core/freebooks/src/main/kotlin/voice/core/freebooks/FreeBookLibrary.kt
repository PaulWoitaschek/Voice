package voice.core.freebooks

import dev.zacsweers.metro.Inject
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import voice.core.audiobookshelf.ServerDownloads
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.freeBookId
import voice.core.data.freeBookIdentifier
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ChapterRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.PlayerController

@Inject
class FreeBookLibrary(
  private val contentRepo: BookContentRepo,
  private val chapterRepo: ChapterRepo,
  private val bookRepository: BookRepository,
  private val downloads: ServerDownloads,
  private val currentBookStore: CurrentBookStore,
  private val playerController: PlayerController,
) {

  val identifiers: Flow<Set<String>> =
    contentRepo
      .flow()
      .map { contents ->
        contents.filter { it.isActive }.mapNotNull { it.id.freeBookIdentifier }.toSet()
      }
      .distinctUntilChanged()

  val hasBooks: Flow<Boolean> = identifiers.map { it.isNotEmpty() }.distinctUntilChanged()

  suspend fun add(detail: FreeBookDetail): BookId {
    val id = freeBookId(detail.book.identifier)
    val chapters =
      detail.chapters.map { chapter ->
        Chapter(
          id = ChapterId(chapter.url),
          name = chapter.name,
          duration = chapter.duration.inWholeMilliseconds,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          fileSize = chapter.size,
          markData = emptyList(),
        )
      }
    val chapterIds = chapters.map { it.id }
    val metadata =
      BookMetadata(
        name = detail.book.title,
        author = detail.book.author,
        album = null,
        title = null,
        genre = null,
        narrator = null,
        series = null,
        part = null,
        cover = null,
        fileLastModified = null,
      )
    val removed = contentRepo.get(id)
    // product: a book that comes back keeps its place and its settings
    val keepsPlace = removed != null && removed.currentChapter in chapterIds
    val content =
      BookContent(
        id = id,
        playbackSpeed = removed?.playbackSpeed ?: 1F,
        skipSilence = removed?.skipSilence ?: false,
        isActive = true,
        lastPlayedAt = removed?.lastPlayedAt ?: Instant.fromEpochMilliseconds(0),
        addedAt = removed?.addedAt ?: Clock.System.now(),
        chapters = chapterIds,
        currentChapter = if (keepsPlace) removed.currentChapter else chapterIds.first(),
        positionInChapter = if (keepsPlace) removed.positionInChapter else 0L,
        gain = removed?.gain ?: 0F,
        metadata = metadata,
        markedCompletedAt = removed?.markedCompletedAt,
        startedBeforeMark = removed?.startedBeforeMark ?: false,
      )
    // order: the chapters first, a book whose chapters are missing doesn't show
    chapterRepo.put(chapters)
    contentRepo.put(content)
    return id
  }

  suspend fun remove(bookId: BookId) {
    // order: first, so that the player cannot load the book again before it unloads it
    currentBookStore.updateData { if (it == bookId) null else it }
    playerController.unload(bookId)
    bookRepository.updateBook(bookId) { it.copy(isActive = false) }
    downloads.remove(bookId)
  }

  suspend fun restore(bookId: BookId) {
    bookRepository.updateBook(bookId) { it.copy(isActive = true) }
  }
}
