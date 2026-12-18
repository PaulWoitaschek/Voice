package voice.core.freebooks

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.audioSeriesIdentifier
import voice.core.data.fitIntoOneBook
import voice.core.data.repo.BookRepository
import voice.core.data.repo.BookmarkRepo
import voice.core.data.repo.ChapterRepo
import voice.core.logging.api.Logger
import voice.core.playback.PlayerController

private val READ_EVERY = 1.days

@SingleIn(AppScope::class)
@Inject
class AudioSeriesRefresh(
  private val catalog: AudioSeriesCatalog,
  private val store: AudioSeriesStore,
  private val bookRepository: BookRepository,
  private val chapterRepo: ChapterRepo,
  private val bookmarkRepo: BookmarkRepo,
  private val downloads: ServerDownloads,
  private val playerController: PlayerController,
  private val clock: Clock,
) {

  private val readLock = Mutex()

  suspend fun refresh(bookId: BookId) {
    val identifier = bookId.audioSeriesIdentifier ?: return
    val series = readLock.withLock {
      val stored = store.data.first()[identifier]
      val now = clock.now().toEpochMilliseconds()
      if (stored != null && (now - stored.feedReadAt).milliseconds in ZERO..<READ_EVERY) return
      if (bookRepository.get(bookId)?.content?.isActive != true) return
      val source = catalog.find(identifier)?.series
      val url = source?.feedUrl ?: stored?.feedUrl ?: return
      val cover = source?.coverUrl ?: stored?.coverUrl ?: return
      // order: count the attempt before the request, even if another player screen opens
      val series = StoredAudioSeries(url, cover, now, stored?.guidByUrl.orEmpty())
      store.updateData { it + (identifier to series) }
      series
    }
    val feed = catalog.feed(series.feedUrl) ?: return
    val book = bookRepository.get(bookId)?.takeIf { it.content.isActive } ?: return
    val before = book.content.chapters
    val episodes = feed.episodes.map { it.toChapter() }
    val inFeed = episodes.associateBy { it.id }
    val existing = before.toSet()
    val added = episodes.filter { it.id !in existing }.associateBy { it.id }.toMutableMap()
    val guids = feed.episodes.guidByUrl()
    val movedByGuid = series.movedEpisodes(guids)
    val reserved = movedByGuid.values.toSet()
    // guard: repeated titles can point to different episodes
    val previousTitles = book.chapters.groupingBy { it.name }.eachCount()
    val byTitle = episodes.groupBy { it.name }
    val retained =
      book.chapters.map { chapter ->
        if (chapter.id in inFeed) return@map chapter
        val title = chapter.name
        val moved =
          if (chapter.id in movedByGuid) {
            added.remove(movedByGuid.getValue(chapter.id))
          } else if (!title.isNullOrBlank() && previousTitles[title] == 1) {
            byTitle[title]
              ?.singleOrNull()
              ?.takeUnless { it.id in reserved }
              ?.let { added.remove(it.id) }
          } else null
        if (downloads.isDownloaded(chapter.id)) chapter else moved
      }
    val updated = retained.filterNotNull() + added.values
    val chapters = updated.map { it.id }
    if (!chapters.fitIntoOneBook()) return
    if (chapters == before) {
      rememberGuids(identifier, series, chapters, guids)
      return
    }
    val download = downloads.states.first()[bookId]
    Logger.d("A series has ${chapters.size} episodes, before it had ${before.size}")

    // guard: an existing episode keeps the duration the player found, including ads
    val newFiles = updated.filter { it.id !in existing }
    if (newFiles.isNotEmpty()) chapterRepo.put(newFiles)
    // guard: when a file moves, the player can be ahead of the last saved position
    val live =
      if (before.any { it !in inFeed }) playerController.livePlaybackState(bookId) else null
    bookRepository.updateBook(bookId) { content ->
      if (content.isActive && content.chapters == before) {
        val latest =
          if (
            live != null &&
              live.chapterId == content.currentChapter &&
              content.positionInChapter == book.content.positionInChapter
          ) {
            content.copy(positionInChapter = live.positionMs)
          } else content
        latest.withEpisodes(retained, updated)
      } else {
        content
      }
    }
    val applied = bookRepository.get(bookId)?.content ?: return
    if (!applied.isActive || applied.chapters != chapters) return
    val moved =
      retained
        .mapIndexedNotNull { index, chapter ->
          if (chapter != null && chapter.id != before[index]) before[index] to chapter.id else null
        }
        .toMap()
    bookmarkRepo.moveBookmarks(book.content, moved)
    rememberGuids(identifier, series, chapters, guids)
    playerController.refreshSeries(bookId)
    if (
      newFiles.isNotEmpty() &&
        (download is BookDownloadState.Downloaded || download is BookDownloadState.Downloading)
    ) {
      downloads.download(bookId)
    }
  }

  private suspend fun rememberGuids(
    identifier: String,
    series: StoredAudioSeries,
    chapters: List<ChapterId>,
    guids: Map<String, String>,
  ) {
    val updatedGuids =
      chapters
        .mapNotNull { id ->
          (guids[id.value] ?: series.guidByUrl[id.value])?.let { id.value to it }
        }
        .toMap()
    if (updatedGuids != series.guidByUrl) {
      store.updateData { all ->
        if (all[identifier] == series) all + (identifier to series.copy(guidByUrl = updatedGuids))
        else all
      }
    }
  }
}

private fun BookContent.withEpisodes(
  retained: List<Chapter?>,
  updated: List<Chapter>,
): BookContent {
  val chapters = updated.map { it.id }
  val current = retained[currentChapterIndex]
  if (current != null) return copy(chapters = chapters, currentChapter = current.id)

  val nextIndex = retained.take(currentChapterIndex).count { it != null }
  val next = updated.getOrNull(nextIndex)
  if (next != null) {
    return copy(chapters = chapters, currentChapter = next.id, positionInChapter = 0)
  }
  // product: without a next episode the place is the end of what is left
  val last = updated.last()
  return copy(chapters = chapters, currentChapter = last.id, positionInChapter = last.duration)
}
