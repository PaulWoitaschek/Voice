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
import voice.core.data.ReadingProgress
import voice.core.data.audioSeriesIdentifier
import voice.core.data.fitIntoOneBook
import voice.core.data.progress
import voice.core.data.repo.BookRepository
import voice.core.data.repo.FileChangeRepo
import voice.core.data.rssFeedId
import voice.core.data.withProgress
import voice.core.logging.api.Logger
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult
import voice.core.playback.PlayerController

private val READ_EVERY = 1.days

@SingleIn(AppScope::class)
@Inject
class AudioSeriesRefresh(
  private val catalog: AudioSeriesCatalog,
  private val store: AudioSeriesStore,
  private val bookRepository: BookRepository,
  private val fileChanges: FileChangeRepo,
  private val downloads: ServerDownloads,
  private val playerController: PlayerController,
  private val playback: FileChangePlayback,
  private val clock: Clock,
) {

  private val readLock = Mutex()

  suspend fun refresh(bookId: BookId) {
    if (bookId.rssFeedId != null) return
    val identifier = bookId.audioSeriesIdentifier ?: return
    val series = readLock.withLock {
      val stored = store.data.first()[identifier]
      val now = clock.now().toEpochMilliseconds()
      if (stored != null && (now - stored.feedReadAt).milliseconds in ZERO..<READ_EVERY) return
      if (bookRepository.get(bookId)?.content?.isActive != true) return
      val source = catalog.find(identifier)
      val url = source?.feedUrl ?: stored?.feedUrl ?: return
      val cover = source?.coverUrl ?: stored?.coverUrl ?: return
      // order: count the attempt before the request, even if another player screen opens
      val series = StoredAudioSeries(url, cover, now, stored?.guidByUrl.orEmpty())
      store.updateData { it + (identifier to series) }
      series
    }
    val feed = catalog.feed(series.feedUrl) ?: return
    val _ = update(bookId, feed.episodes, series)
  }

  internal suspend fun update(
    bookId: BookId,
    episodes: List<FreeBookChapter>,
    catalogSeries: StoredAudioSeries?,
  ): Boolean =
    playerController.changeEpisodes(bookId) {
      applyFeed(bookId, catalogSeries, episodes)
    }

  private suspend fun applyFeed(
    bookId: BookId,
    series: StoredAudioSeries?,
    incoming: List<FreeBookChapter>,
  ): FileChangeResult {
    val identifier = bookId.audioSeriesIdentifier ?: return FileChangeResult.Rejected
    if (series != null && store.data.first()[identifier] != series) return FileChangeResult.Rejected
    val book =
      bookRepository.get(bookId)?.takeIf { it.content.isActive } ?: return FileChangeResult.Rejected
    val before = book.content.chapters
    val existing = before.toSet()
    val added = incoming.map { it.toChapter() }.associateByTo(linkedMapOf()) { it.id }
    val guids = incoming.guidByUrl()
    val movedByGuid = series?.movedEpisodes(guids, existing).orEmpty()
    val retained =
      book.chapters.map { chapter ->
        val id = chapter.id
        val target = movedByGuid[id]
        val listed = id in added
        // guard: a download at a reused address can contain either episode
        if (
          listed &&
            (target == null ||
              id.value !in guids ||
              downloads.isDownloaded(id, includePartial = true))
        ) {
          added.remove(id)
          return@map chapter
        }
        // product: manual refresh keeps older episodes even if the feed drops them
        if (series == null) return@map chapter
        val moved = target?.let { added.remove(it) }
        when {
          !listed && downloads.isDownloaded(id, includePartial = false) -> chapter
          moved?.duration == 0L -> moved.copy(duration = chapter.duration)
          else -> moved
        }
      }
    val updated = retained.filterNotNull() + added.values
    val chapters = updated.map { it.id }
    if (!chapters.fitIntoOneBook()) return FileChangeResult.Rejected
    if (chapters == before) {
      if (series != null) rememberGuids(identifier, series, chapters, guids)
      return FileChangeResult.Saved
    }

    val moved =
      retained
        .mapIndexedNotNull { index, chapter ->
          if (chapter != null && chapter.id != before[index]) before[index] to chapter.id else null
        }
        .toMap()
    var continueDownload = false
    suspend fun save(): Boolean {
      // order: changeFiles can save a later pause while the feed update waits
      val latest = if (moved.isEmpty()) book else bookRepository.get(bookId) ?: return false
      val current = latest.currentChapter
      val target = moved[current.id]
      val newFiles = updated.mapNotNull { chapter ->
        when {
          // guard: an existing episode keeps the duration the player found, including ads
          chapter.id in existing && chapter.id !in moved -> null
          chapter.id == target &&
            latest.content.needsPreviousDuration(current.id, chapter.duration) ->
            chapter.copy(duration = maxOf(current.duration, chapter.duration))
          else -> chapter
        }
      }
      if (newFiles.isNotEmpty()) {
        val download = downloads.states.first()[bookId]
        continueDownload =
          download is BookDownloadState.Downloading ||
            (download is BookDownloadState.Downloaded && !download.onlyFromOtherSeries)
      }
      return fileChanges.replace(book.content, newFiles, moved::episodePosition) { content ->
        content.withEpisodes(retained, updated, added.keys.firstOrNull())
      }
    }
    val appending = chapters.take(before.size) == before
    if (appending && book.content.progress != ReadingProgress.Finished) {
      if (!save()) return FileChangeResult.Rejected
      playerController.refreshSeries(bookId)
    } else {
      val result = playback.changeFiles(setOf(bookId), ::save)
      if (result != FileChangeResult.Saved) return result
    }
    Logger.d("A series has ${chapters.size} episodes, before it had ${before.size}")
    if (series != null) rememberGuids(identifier, series, chapters, guids)
    if (continueDownload) downloads.download(bookId)
    return FileChangeResult.Saved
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
  firstNew: ChapterId?,
): BookContent {
  val chapters = updated.map { it.id }
  when (val saved = progress) {
    ReadingProgress.NotStarted -> return withProgress(saved, chapters)
    ReadingProgress.Finished ->
      return withProgress(ReadingProgress.Finished.afterAppend(firstNew), chapters)
    is ReadingProgress.InProgress -> Unit
  }
  val current = retained[currentChapterIndex]
  if (current != null) return copy(chapters = chapters, currentChapter = current.id)

  val nextIndex = retained.take(currentChapterIndex).count { it != null }
  val next = updated.getOrNull(nextIndex)
  if (next != null) {
    return copy(
      chapters = chapters,
      currentChapter = next.id,
      positionInChapter = 0,
    )
  }
  // product: without a next episode the place is the end of what is left
  val last = updated.last()
  return copy(chapters = chapters, currentChapter = last.id, positionInChapter = last.duration)
}
