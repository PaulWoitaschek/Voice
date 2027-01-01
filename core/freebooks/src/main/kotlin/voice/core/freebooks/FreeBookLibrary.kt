package voice.core.freebooks

import dev.zacsweers.metro.Inject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import voice.core.audiobookshelf.ServerDownloads
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ReadingProgress
import voice.core.data.isCatalogSeries
import voice.core.data.progress
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ChapterRepo
import voice.core.data.repo.FileChangeRepo
import voice.core.data.rssFeedId
import voice.core.data.store.CurrentBookStore
import voice.core.data.withProgress
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult
import voice.core.playback.PlayerController

@Inject
class FreeBookLibrary(
  private val contentRepo: BookContentRepo,
  private val chapterRepo: ChapterRepo,
  private val fileChanges: FileChangeRepo,
  private val bookRepository: BookRepository,
  private val downloads: ServerDownloads,
  private val currentBookStore: CurrentBookStore,
  private val playerController: PlayerController,
  private val playback: FileChangePlayback,
  private val seriesStore: AudioSeriesStore,
  private val clock: Clock,
) {

  val ids: Flow<Set<BookId>> =
    contentRepo
      .flow()
      .map { contents ->
        contents.filter { it.isActive && it.id.isCatalogSeries }.map { it.id }.toSet()
      }
      .distinctUntilChanged()

  val hasBooks: Flow<Boolean> = ids.map { it.isNotEmpty() }.distinctUntilChanged()

  val savedFeeds: Flow<List<RssSource>> =
    combine(contentRepo.flow(), seriesStore.data) { contents, stored ->
        contents
          .asSequence()
          .filter { it.isActive }
          .mapNotNull { it.id.rssFeedId }
          .groupingBy { it }
          .eachCount()
          .mapNotNull { (id, count) ->
            val feed = stored["rss/$id"]?.rss ?: return@mapNotNull null
            RssSource(id, feed.displayTitle, feed.displayAuthor, count)
          }
          .sortedBy { it.title.lowercase() }
      }
      .distinctUntilChanged()

  val rssSources: Flow<Map<String, String>> =
    savedFeeds.map { feeds -> feeds.associate { it.id to it.title } }.distinctUntilChanged()

  fun moreFromFeed(book: BookContent): Flow<String?> {
    val id = book.id.rssFeedId ?: return flowOf(null)
    val chapters = book.chapters.mapTo(mutableSetOf()) { it.value }
    return seriesStore.data
      .map { stored ->
        val feed = stored["rss/$id"]?.rss ?: return@map null
        val hasMore =
          if (feed.episodes.isEmpty()) {
            feed.urls.keys.any { it !in chapters }
          } else {
            feed.episodes.any { it.url !in chapters }
          }
        if (hasMore) feed.displayTitle else null
      }
      .distinctUntilChanged()
  }

  internal suspend fun rssBook(id: BookId) = bookRepository.get(id)

  internal suspend fun show(id: BookId) {
    bookRepository.updateCustomMetadata(id) { it.copy(hidden = false) }
  }

  internal suspend fun addBooks(
    books: List<FreeBookDetail>,
    seasons: Map<BookId, RssFollow> = emptyMap(),
  ) {
    if (books.isEmpty()) return
    // order: the library skips books with missing chapters
    chapterRepo.put(books.flatMap { it.chapters }.map { it.toChapter() })
    contentRepo.put(
      books.map { detail ->
        val chapters = detail.chapters.map { ChapterId(it.url) }
        BookContent(
          id = detail.book.id,
          playbackSpeed = 1F,
          skipSilence = false,
          isActive = true,
          lastPlayedAt = Instant.fromEpochMilliseconds(0),
          addedAt = clock.now(),
          chapters = chapters,
          currentChapter = chapters.first(),
          positionInChapter = 0L,
          status = BookCategory.NOT_STARTED,
          gain = 0F,
          metadata = detail.book.metadata(seasons[detail.book.id]),
        )
      },
    )
  }

  private fun FreeBook.metadata(season: RssFollow? = null) =
    BookMetadata(
      name = title,
      author = author,
      album = null,
      title = null,
      genre = null,
      narrator = null,
      series = season?.series,
      part = season?.season?.toString(),
      cover = null,
      fileLastModified = null,
    )

  suspend fun add(detail: FreeBookDetail): BookId {
    val id = detail.book.id
    val series = detail.book
    val removed = contentRepo.get(id)
    val guids = detail.chapters.guidByUrl()
    val stored =
      StoredAudioSeries(
        feedUrl = series.feedUrl,
        coverUrl = series.coverUrl,
        feedReadAt = clock.now().toEpochMilliseconds(),
        guidByUrl = guids,
      )
    if (removed == null) {
      seriesStore.updateData { it + (series.identifier to stored) }
      addBooks(listOf(detail))
      return id
    }
    val previous = seriesStore.data.first()[series.identifier]
    val moved = previous?.movedEpisodes(guids, removed.chapters.toSet()).orEmpty()
    val oldIds = removed.chapters.associateBy { moved[it] ?: it }
    val chapters =
      detail.chapters.map { episode ->
        val chapter = episode.toChapter()
        val oldId = oldIds[chapter.id]
        if (oldId != null && removed.needsPreviousDuration(oldId, chapter.duration)) {
          val previousDuration = chapterRepo.get(oldId)?.duration ?: 0L
          chapter.copy(duration = maxOf(previousDuration, chapter.duration))
        } else chapter
      }
    val chapterIds = chapters.map { it.id }
    suspend fun save() =
      fileChanges.replace(removed, chapters, moved::episodePosition) { current ->
        val next =
          when (val saved = current.progress) {
            ReadingProgress.NotStarted -> saved
            ReadingProgress.Finished ->
              ReadingProgress.Finished.afterAppend(chapterIds.firstOrNull { it !in oldIds })
            is ReadingProgress.InProgress -> {
              val place =
                (moved[current.currentChapter] ?: current.currentChapter).takeIf {
                  it in chapterIds
                }
              ReadingProgress.InProgress(
                if (place != null) saved.position.copy(chapterId = place)
                else BookPosition(chapterIds.first(), 0),
              )
            }
          }
        current.withProgress(next, chapterIds).copy(isActive = true, metadata = series.metadata())
      }
    val saved = playerController.changeEpisodes(id) { playback.changeFiles(setOf(id), ::save) }
    if (saved) seriesStore.updateData { it + (series.identifier to stored) }
    return id
  }

  suspend fun isFirstFreeBook(id: BookId): Boolean =
    contentRepo.all().filter { it.id.isCatalogSeries }.minByOrNull { it.addedAt }?.id == id

  suspend fun remove(bookId: BookId) {
    // order: first, so that the player cannot load the book again before it unloads it
    currentBookStore.clearIf { it == bookId }
    playerController.unload(bookId)
    bookRepository.updateBook(bookId) { it.copy(isActive = false) }
    downloads.remove(bookId)
  }

  suspend fun restore(bookId: BookId) {
    bookRepository.updateBook(bookId) { it.copy(isActive = true) }
  }
}

internal suspend fun PlayerController.changeEpisodes(
  id: BookId,
  change: suspend () -> FileChangeResult,
): Boolean {
  while (true) {
    when (change()) {
      FileChangeResult.Saved -> return true
      FileChangeResult.Rejected -> return false
      FileChangeResult.Deferred -> {
        livePlaybackStateFlow(id).first { it?.wantsPlayback != true }
        // guard: a load or seek can still need the main thread while playback is paused
        delay(200.milliseconds)
      }
    }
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

internal fun BookContent.needsPreviousDuration(episode: ChapterId, feedDuration: Long): Boolean =
  feedDuration == 0L ||
    (episode == currentChapter &&
      progress is ReadingProgress.InProgress &&
      positionInChapter >= feedDuration)

internal fun Map<ChapterId, ChapterId>.episodePosition(
  chapterId: ChapterId,
  time: Long,
): BookPosition? = get(chapterId)?.let { BookPosition(it, time) }
