package voice.core.playback.session

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.zacsweers.metro.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.LockScreenSliderStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.history.CommandSourceResolver
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.saveProgress
import voice.core.playback.session.search.BookSearchHandler
import voice.core.playback.session.search.BookSearchParser
import voice.core.search.BookSearch

@Inject
class LibrarySessionCallback(
  private val mediaItemProvider: MediaItemProvider,
  private val scope: CoroutineScope,
  private val player: VoicePlayer,
  private val bookSearchParser: BookSearchParser,
  private val bookSearchHandler: BookSearchHandler,
  private val currentBookStoreId: CurrentBookStore,
  private val bookRepository: BookRepository,
  private val commandSourceResolver: CommandSourceResolver,
  private val context: Context,
  private val lockScreenSliderStore: LockScreenSliderStore,
  private val bookSearch: BookSearch,
  private val positionUpdater: PositionUpdater,
  private val coordinator: PlaybackCoordinator,
) : MediaLibrarySession.Callback {

  private var notificationCommandsJob: Job? = null

  override fun onMediaButtonEvent(
    session: MediaSession,
    controllerInfo: ControllerInfo,
    intent: Intent,
  ): Boolean {
    commandSourceResolver.onMediaButtonEvent(controllerInfo)
    keepAwakeForResume(intent)
    return super.onMediaButtonEvent(session, controllerInfo, intent)
  }

  private fun keepAwakeForResume(intent: Intent) {
    val event =
      IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        ?: return
    if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0 || player.playWhenReady)
      return
    if (
      event.keyCode != KeyEvent.KEYCODE_HEADSETHOOK &&
        event.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
    )
      return
    val power = context.getSystemService(PowerManager::class.java)
    if (power.isInteractive) return

    // platform: The CPU can sleep while Media3 waits for a second press.
    power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Voice:MediaButton").acquire(2_000L)
  }

  override fun onSetMediaItems(
    mediaSession: MediaSession,
    controller: ControllerInfo,
    mediaItems: MutableList<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
  ): ListenableFuture<MediaItemsWithStartPosition> {
    Logger.d(
      "onSetMediaItems(mediaItems.size=${mediaItems.size}, startIndex=$startIndex, startPosition=$startPositionMs)",
    )
    return scope.reportingFuture {
      val item = mediaItems.getOrNull(startIndex) ?: mediaItems.firstOrNull()
      item?.let { loadItem(it) } ?: throw UnsupportedOperationException()
    }
  }

  private suspend fun loadItem(item: MediaItem): MediaItemsWithStartPosition? {
    val selected = currentBookStoreId.data.first()
    // guard: the book can play already, and while it plays the stored position lags behind
    if (player.playWhenReady) positionUpdater.flushPositionNow()
    val query = item.requestMetadata.searchQuery
    if (query != null) {
      val search = bookSearchParser.parse(query, item.requestMetadata.extras)
      val id = bookSearchHandler.handle(search)?.id ?: return null
      return loadItems(id, selected)
    }
    return when (val id = item.mediaId.toMediaIdOrNull()) {
      is MediaId.Book -> loadItems(id.id, selected)
      is MediaId.ChapterMark -> loadItems(id.bookId, selected, mark = id)
      else -> null
    }
  }

  private suspend fun loadItems(
    bookId: BookId,
    expectedSelection: BookId?,
    mark: MediaId.ChapterMark? = null,
    onlyIfIdle: Boolean = false,
  ): MediaItemsWithStartPosition? =
    coordinator.loadBook(bookId) {
      val initial = bookRepository.get(bookId) ?: return@loadBook null
      if (!initial.content.isActive || !isCurrent(expectedSelection)) return@loadBook null
      if (saveProgress { player.saveDefaultSpeed(initial) } == null) return@loadBook null
      if (expectedSelection != bookId) {
        currentBookStoreId.replaceIfCurrent(expectedSelection, bookId) {
          coordinator.session?.player === player
        }
      }
      val book = bookRepository.get(bookId)?.takeIf { it.content.isActive } ?: return@loadBook null
      if (!isCurrent(bookId)) return@loadBook null
      if (onlyIfIdle && player.playbackState != Player.STATE_IDLE) return@loadBook null
      val start = if (!onlyIfIdle && mark == null) book.startForPlay() else book
      val items = mediaItemProvider.mediaItemsWithStartPosition(start, mark)
      player.applySettings(
        if (mark == null) start.content else book.content.copy(status = BookCategory.CURRENT),
      )
      // order: Media3 sets the items after the callback returns.
      coordinator.onMediaItemChanged(
        items.mediaItems.getOrNull(items.startIndex) ?: items.mediaItems.firstOrNull(),
      )
      items
    }

  private suspend fun isCurrent(id: BookId?): Boolean =
    currentBookStoreId.data.first() == id && coordinator.session?.player === player

  override fun onGetLibraryRoot(
    session: MediaLibrarySession,
    browser: ControllerInfo,
    params: LibraryParams?,
  ): ListenableFuture<LibraryResult<MediaItem>> {
    Logger.d("onGetLibraryRoot(isRecent=${params?.isRecent == true})")
    val mediaItem =
      if (params?.isRecent == true) {
        mediaItemProvider.recent()
          ?: return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED))
      } else {
        mediaItemProvider.root()
      }
    return Futures.immediateFuture(LibraryResult.ofItem(mediaItem, params))
  }

  override fun onGetItem(
    session: MediaLibrarySession,
    browser: ControllerInfo,
    mediaId: String,
  ): ListenableFuture<LibraryResult<MediaItem>> = scope.reportingFuture {
    val item = mediaItemProvider.item(mediaId)
    if (item != null) {
      LibraryResult.ofItem(item, null)
    } else {
      LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
    }
  }

  override fun onGetChildren(
    session: MediaLibrarySession,
    browser: ControllerInfo,
    parentId: String,
    page: Int,
    pageSize: Int,
    params: LibraryParams?,
  ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.reportingFuture {
    val children = mediaItemProvider.children(parentId)
    if (children != null) {
      LibraryResult.ofItemList(children, params)
    } else {
      LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
    }
  }

  override fun onSearch(
    session: MediaLibrarySession,
    browser: ControllerInfo,
    query: String,
    params: LibraryParams?,
  ): ListenableFuture<LibraryResult<Void>> = scope.reportingFuture {
    session.notifySearchResultChanged(browser, query, search(query).size, params)
    LibraryResult.ofVoid()
  }

  override fun onGetSearchResult(
    session: MediaLibrarySession,
    browser: ControllerInfo,
    query: String,
    page: Int,
    pageSize: Int,
    params: LibraryParams?,
  ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.reportingFuture {
    LibraryResult.ofItemList(search(query), params)
  }

  private suspend fun search(query: String): List<MediaItem> {
    return bookSearch.search(query).map { mediaItemProvider.mediaItem(it.book) }
  }

  override fun onPlaybackResumption(
    mediaSession: MediaSession,
    controller: ControllerInfo,
    isForPlayback: Boolean,
  ): ListenableFuture<MediaItemsWithStartPosition> {
    Logger.d("onPlaybackResumption")
    return scope.reportingFuture {
      val bookId = currentBookStoreId.data.first() ?: throw UnsupportedOperationException()
      if (isForPlayback) {
        loadItems(bookId, expectedSelection = bookId) ?: throw UnsupportedOperationException()
      } else {
        val currentBook = bookRepository.get(bookId) ?: throw UnsupportedOperationException()
        if (!isCurrent(bookId)) throw UnsupportedOperationException()
        // platform: System UI shows this item on its resumption card, so it needs the book, not a
        // chapter.
        MediaItemsWithStartPosition(
          listOf(mediaItemProvider.mediaItem(currentBook)),
          C.INDEX_UNSET,
          C.TIME_UNSET,
        )
      }
    }
  }

  override fun onConnect(
    session: MediaSession,
    controller: ControllerInfo,
  ): ConnectionResult {
    if (controller.packageName != context.packageName) {
      val controllerKind =
        when {
          session.isAutoCompanionController(controller) -> "Android Auto"
          session.isAutomotiveController(controller) -> "Android Automotive"
          else -> "another app"
        }
      Logger.d("onConnect from $controllerKind")
    }

    if (
      player.playbackState == Player.STATE_IDLE &&
        controller.packageName == "com.google.android.projection.gearhead"
    ) {
      Logger.d("Preparing current book so it shows up as recently played")
      scope.launch {
        prepareCurrentBook()
      }
    }

    return ConnectionResult.accept(
      ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS,
      ConnectionResult.DEFAULT_PLAYER_COMMANDS,
    )
  }

  override fun onPostConnect(
    session: MediaSession,
    controller: ControllerInfo,
  ) {
    if (!session.isMediaNotificationController(controller)) return
    // platform: The notification controller's commands become the platform session's actions, which
    // the lock screen reads.
    notificationCommandsJob?.cancel()
    notificationCommandsJob = scope.launch {
      lockScreenSliderStore.data.distinctUntilChanged().collect { lockScreenSlider ->
        val playerCommands =
          if (lockScreenSlider) {
            ConnectionResult.DEFAULT_PLAYER_COMMANDS
          } else {
            ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
              .remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
              .build()
          }
        session.setAvailableCommands(
          controller,
          ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS,
          playerCommands,
        )
      }
    }
  }

  override fun onDisconnected(
    session: MediaSession,
    controller: ControllerInfo,
  ) {
    if (session.isMediaNotificationController(controller)) {
      notificationCommandsJob?.cancel()
      notificationCommandsJob = null
    }
  }

  private suspend fun prepareCurrentBook() {
    val bookId = currentBookStoreId.data.first() ?: return
    val items = loadItems(bookId, expectedSelection = bookId, onlyIfIdle = true) ?: return
    player.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
    player.prepare()
  }
}

// platform: Media3 only logs a failed future. An UnsupportedOperationException is how it expects to
// be told that something isn't supported, so that one isn't a bug.
private fun <T> CoroutineScope.reportingFuture(
  block: suspend CoroutineScope.() -> T,
): ListenableFuture<T> = future {
  try {
    block()
  } catch (e: Exception) {
    if (e !is CancellationException && e !is UnsupportedOperationException) {
      Logger.nonFatal(e)
    }
    throw e
  }
}
