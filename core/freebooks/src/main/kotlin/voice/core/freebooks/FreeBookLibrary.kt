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
import voice.core.data.isFreeBook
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
  private val seriesStore: AudioSeriesStore,
  private val clock: Clock,
) {

  val ids: Flow<Set<BookId>> =
    contentRepo
      .flow()
      .map { contents -> contents.filter { it.isActive && it.id.isFreeBook }.map { it.id }.toSet() }
      .distinctUntilChanged()

  val hasBooks: Flow<Boolean> = ids.map { it.isNotEmpty() }.distinctUntilChanged()

  suspend fun add(detail: FreeBookDetail): BookId {
    val id = detail.book.id
    val series = detail.book.series
    if (series != null) {
      val stored =
        StoredAudioSeries(
          feedUrl = series.feedUrl,
          coverUrl = series.coverUrl,
          feedReadAt = clock.now().toEpochMilliseconds(),
        )
      seriesStore.updateData { it + (detail.book.identifier to stored) }
    }
    val chapters = detail.chapters.map { it.toChapter() }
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
        addedAt = removed?.addedAt ?: clock.now(),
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

  suspend fun isFirstFreeBook(id: BookId): Boolean =
    contentRepo.all().filter { it.id.isFreeBook }.minByOrNull { it.addedAt }?.id == id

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

internal fun FreeBookChapter.toChapter(): Chapter =
  Chapter(
    id = ChapterId(url),
    name = name,
    duration = duration.inWholeMilliseconds,
    fileLastModified = Instant.fromEpochMilliseconds(0),
    fileSize = size,
    markData = emptyList(),
  )
