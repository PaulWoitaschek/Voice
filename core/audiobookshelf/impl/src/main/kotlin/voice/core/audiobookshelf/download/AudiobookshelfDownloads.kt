package voice.core.audiobookshelf.download

import android.app.Notification
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.isCatalogSeries
import voice.core.data.isStreamed
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
public class AudiobookshelfDownloads
internal constructor(
  private val context: Context,
  private val media: AudiobookshelfMedia,
  private val bookRepository: BookRepository,
  private val preferencesStore: PreferencesStore,
  private val notifications: DownloadNotifications,
  sdCard: SdCard,
) : ServerDownloads {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val files = MutableStateFlow<Map<String, FileDownload>>(emptyMap())
  private val refused = MutableStateFlow<Map<String, FileDownload>>(emptyMap())
  private val notMetRequirements = MutableStateFlow(0)
  private val initialized = MutableStateFlow(false)
  private var ticking = false
  private var appVisible = false

  override val storage: SharedFlow<DownloadStorageState> =
    combine(preferencesStore.data, sdCard.present) { preferences, present ->
        DownloadStorageState(preferences.downloadStorage, present)
      }
      .distinctUntilChanged()
      .shareIn(scope, SharingStarted.Eagerly, replay = 1)

  // product: while the SD card is missing its downloads count as not there
  private val present: Flow<Map<String, FileDownload>> =
    combine(files, refused, storage) { files, refused, storage ->
      if (storage.sdCardMissing) refused else files
    }

  internal val downloadManager: DownloadManager by lazy {
    val executor = Executors.newFixedThreadPool(2)
    DownloadManager(
        context,
        DefaultDownloadIndex(media.databaseProvider),
        { request -> media.downloader(request, executor) },
      )
      .apply {
        maxParallelDownloads = 2
        addListener(
          object : DownloadManager.Listener {
            override fun onInitialized(downloadManager: DownloadManager) {
              scope.launch {
                val stored = withContext(Dispatchers.IO) { storedDownloads(downloadManager) }
                // guard: what changed while the index was read is newer
                files.update { stored + it }
                initialized.value = true
                keepTickingWhileDownloading()
              }
            }

            override fun onDownloadChanged(
              downloadManager: DownloadManager,
              download: Download,
              finalException: Exception?,
            ) {
              if (finalException != null) Logger.w(finalException, "A download failed")
              files.update { it + (download.request.id to download.snapshot()) }
              keepTickingWhileDownloading()
            }

            override fun onDownloadRemoved(
              downloadManager: DownloadManager,
              download: Download,
            ) {
              files.update { it - download.request.id }
            }

            override fun onRequirementsStateChanged(
              downloadManager: DownloadManager,
              requirements: Requirements,
              notMetRequirements: Int,
            ) {
              this@AudiobookshelfDownloads.notMetRequirements.value = notMetRequirements
            }
          },
        )
      }
  }

  // ux: null until the stored downloads are read, so a downloaded book never looks streamed
  private val tracked: StateFlow<Map<BookId, BookDownload>?> =
    combine(
        initialized,
        present,
        notMetRequirements,
        bookRepository.flow(),
      ) { initialized, files, notMetRequirements, books ->
        if (!initialized) return@combine null
        val waitingFor =
          when {
            notMetRequirements and Requirements.NETWORK_UNMETERED != 0 -> WaitingFor.Wifi
            notMetRequirements and Requirements.NETWORK != 0 -> WaitingFor.Connection
            else -> null
          }
        books
          .filter { it.id.isStreamed }
          .mapNotNull { book ->
            val state =
              bookDownloadState(book.id, book.chapters, files, waitingFor) ?: return@mapNotNull null
            book.id to BookDownload(book, state)
          }
          .toMap()
      }
      .stateIn(scope, SharingStarted.Eagerly, null)

  private val known: Flow<Map<BookId, BookDownload>> = tracked.filterNotNull()

  // product: the notification channel comes with the first download, as long as there is none it
  // stays out of the settings
  internal fun start() {
    scope.launch {
      val manager = downloadManager
      manager.requirements = requirements(preferencesStore.data.first().downloadOverMobileData)
      notMetRequirements.value = manager.notMetRequirements
      // guard: downloads to a missing SD card would fail, they wait for the card instead
      storage
        .map { it.sdCardMissing }
        .distinctUntilChanged()
        .collect { missing ->
          manager.setStopReason(
            null,
            if (missing) STOP_REASON_SD_CARD_MISSING else Download.STOP_REASON_NONE,
          )
          val waiting = files.value.values.any { it.state == Download.STATE_STOPPED }
          if (!missing && waiting && appVisible) startService()
        }
    }
    notifyResults()
  }

  internal fun onAppVisible() {
    appVisible = true
    // platform: downloads that were cut off go on, which may only start while Voice is visible
    scope.launch {
      initialized.first { it }
      if (files.value.values.any { it.state.isActive() }) startService()
    }
  }

  internal fun onAppHidden() {
    appVisible = false
  }

  override val states: Flow<Map<BookId, BookDownloadState>> =
    known.map { tracked -> tracked.mapValues { it.value.state } }.distinctUntilChanged()

  override val books: Flow<List<BookDownload>> =
    known
      .map { tracked ->
        tracked.values.sortedBy { it.book.name.lowercase() }
      }
      .distinctUntilChanged()

  override val usedBytes: Flow<Long> =
    present
      .map { files ->
        files.values.sumOf { it.bytesDownloaded }
      }
      .distinctUntilChanged()

  override val downloadOverMobileData: Flow<Boolean> =
    preferencesStore.data.map { it.downloadOverMobileData }.distinctUntilChanged()

  override suspend fun setDownloadOverMobileData(enabled: Boolean) {
    preferencesStore.updateData { it.copy(downloadOverMobileData = enabled) }
    withContext(Dispatchers.Main) {
      downloadManager.requirements = requirements(enabled)
    }
  }

  override suspend fun setStorage(storage: DownloadStorage) {
    removeAll()
    initialized.first { it }
    files.first { it.isEmpty() }
    preferencesStore.updateData { it.copy(downloadStorage = storage) }
    withContext(Dispatchers.IO) { media.clearCache() }
  }

  override suspend fun shouldAskForNotifications(): Boolean =
    !preferencesStore.data.first().askedForNotifications

  override suspend fun onAskedForNotifications() {
    preferencesStore.updateData { it.copy(askedForNotifications = true) }
  }

  override suspend fun download(bookId: BookId) {
    if (storage.first().sdCardMissing) {
      val book = bookRepository.get(bookId) ?: return
      refused.update { refused ->
        refused +
          book.chapters.associate { it.id.value to FileDownload(bookId, Download.STATE_FAILED, 0) }
      }
      return
    }
    refused.value = emptyMap()
    if (addMissingFiles(bookId)) startService()
  }

  override suspend fun remove(bookId: BookId) {
    remove(setOf(bookId))
  }

  override suspend fun isDownloaded(chapterId: ChapterId, includePartial: Boolean): Boolean {
    initialized.first { it }
    val file = files.value[chapterId.value] ?: return false
    return includePartial || file.state == Download.STATE_COMPLETED
  }

  private suspend fun remove(bookIds: Set<BookId>) {
    refused.update { refused -> refused.filterValues { it.bookId !in bookIds } }
    withContext(Dispatchers.Main) {
      files.value
        .filterValues { it.bookId in bookIds }
        .keys
        .forEach { downloadManager.removeDownload(it) }
    }
    bookIds.forEach(notifications::cancelResult)
  }

  override suspend fun removeAll() {
    refused.value = emptyMap()
    withContext(Dispatchers.Main) {
      downloadManager.removeAllDownloads()
    }
    notifications.cancelResults()
  }

  // product: the downloads of free books stay, they don't belong to the account
  internal suspend fun removeServerDownloads() {
    withContext(Dispatchers.Main) {
      val manager = downloadManager
      // order: before that, the downloads from the last run of Voice are unknown
      initialized.first { it }
      files.value.keys.filter(::isServerFile).forEach(manager::removeDownload)
    }
    notifications.cancelResults()
  }

  internal suspend fun reconcile(bookId: BookId? = null) {
    // guard: the files on a missing SD card can't be removed or added to
    if (storage.first().sdCardMissing) return
    initialized.first { it }
    val books =
      if (bookId == null) bookRepository.all().filter { it.id.isStreamed }
      else listOf(bookRepository.get(bookId)?.takeIf { it.content.isActive } ?: return)
    val current = books.flatMap { book -> book.chapters.map { it.id.value } }.toSet()
    val present =
      if (bookId == null) files.value else files.value.filterValues { it.bookId == bookId }
    // guard: by its book, as the server can replace all files of a book at once
    val downloadedBooks =
      present.values.filter { it.state != Download.STATE_REMOVING }.mapNotNull { it.bookId }.toSet()
    withContext(Dispatchers.Main) {
      (present.keys - current).forEach { downloadManager.removeDownload(it) }
    }
    val added =
      books
        .filter { book ->
          book.id in downloadedBooks && book.chapters.any { present[it.id.value] == null }
        }
        .map { addMissingFiles(it.id) }
    if (added.any { it } && appVisible) startService()
  }

  internal fun onNotificationAction(
    intent: Intent,
    onDone: () -> Unit,
  ) {
    scope.launch {
      try {
        val bookIds = intent.bookIds()
        when (intent.action) {
          DownloadActionReceiver.ACTION_STOP -> remove(bookIds)
          DownloadActionReceiver.ACTION_RETRY -> bookIds.forEach { download(it) }
        }
      } finally {
        onDone()
      }
    }
  }

  internal fun foregroundNotification(current: List<Download>): Notification {
    val bookIds = current.filter { it.state.isActive() }.mapNotNull { it.bookId() }.toSet()
    return notifications.progress(activeDownloads(bookIds))
  }

  internal fun hasActiveDownloads(): Boolean =
    downloadManager.currentDownloads.any { it.state.isActive() }

  internal val foregroundNotificationChanges: Flow<Unit> =
    known
      .map { tracked -> activeDownloads(tracked.keys).map { it.book.name to it.state } }
      .distinctUntilChanged()
      .map {}

  private fun activeDownloads(bookIds: Set<BookId>): List<ActiveDownload> {
    val tracked = tracked.value.orEmpty()
    return bookIds.mapNotNull { bookId ->
      val download = tracked[bookId] ?: return@mapNotNull null
      val state = download.state as? BookDownloadState.Downloading ?: return@mapNotNull null
      ActiveDownload(download.book, state)
    }
  }

  private suspend fun addMissingFiles(bookId: BookId): Boolean {
    if (!bookId.isStreamed) return false
    val book = bookRepository.get(bookId) ?: return false
    return withContext(Dispatchers.Main) {
      val present = files.value
      val catalogSeries = bookId.isCatalogSeries
      val missing =
        book.chapters.filter { chapter ->
          val file = present[chapter.id.value] ?: return@filter true
          file.state != Download.STATE_COMPLETED &&
            !(catalogSeries && file.bookId != bookId && file.state.isActive())
        }
      missing.forEach { chapter ->
        val request =
          DownloadRequest.Builder(chapter.id.value, chapter.id.value.toUri())
            .setData(bookId.value.encodeToByteArray())
            .build()
        downloadManager.addDownload(request)
      }
      notifications.cancelResult(bookId)
      missing.isNotEmpty()
    }
  }

  private fun startService() {
    try {
      DownloadService.startForeground(context, AudiobookshelfDownloadService::class.java)
    } catch (e: IllegalStateException) {
      // platform: in the background Android doesn't allow it, the downloads go on once Voice is
      // visible
      Logger.w(e, "Could not start the downloads")
    }
  }

  // product: tells about books that finished while the listener was elsewhere, Voice itself shows
  // it on the cover
  private fun notifyResults() {
    scope.launch {
      var previous: Map<BookId, BookDownload>? = null
      known.collect { current ->
        val before = previous
        previous = current
        if (before == null) return@collect
        current.forEach { (bookId, download) ->
          val wasDownloading = before[bookId]?.state is BookDownloadState.Downloading
          when (download.state) {
            is BookDownloadState.Downloaded ->
              if (wasDownloading && !appVisible) notifications.downloaded(download.book)
            BookDownloadState.Failed ->
              if (wasDownloading && !appVisible) notifications.failed(download.book)
            is BookDownloadState.Downloading,
            BookDownloadState.NotDownloaded -> Unit
          }
        }
      }
    }
  }

  private fun storedDownloads(manager: DownloadManager): Map<String, FileDownload> = buildMap {
    manager.downloadIndex.getDownloads().use { cursor ->
      while (cursor.moveToNext()) {
        put(cursor.download.request.id, cursor.download.snapshot())
      }
    }
  }

  private fun keepTickingWhileDownloading() {
    if (ticking || files.value.values.none { it.state == Download.STATE_DOWNLOADING }) return
    ticking = true
    scope.launch {
      while (files.value.values.any { it.state == Download.STATE_DOWNLOADING }) {
        delay(1.seconds)
        val current = downloadManager.currentDownloads.associate { it.request.id to it.snapshot() }
        files.value += current
      }
      ticking = false
    }
  }
}

private const val STOP_REASON_SD_CARD_MISSING = 1

private fun Download.bookId(): BookId? =
  request.data.takeIf { it.isNotEmpty() }?.decodeToString()?.let(::BookId)

// platform: the progress of a running download changes in place, a snapshot can tell it apart from
// before
private fun Download.snapshot(): FileDownload =
  FileDownload(
    bookId = bookId(),
    state = state,
    bytesDownloaded = bytesDownloaded,
  )

private fun requirements(overMobileData: Boolean): Requirements {
  return Requirements(if (overMobileData) Requirements.NETWORK else Requirements.NETWORK_UNMETERED)
}
