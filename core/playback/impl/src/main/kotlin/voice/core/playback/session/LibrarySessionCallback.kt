package voice.core.playback.session

import android.content.Context
import android.content.Intent
import android.os.Bundle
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
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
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
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.isAudioSeries
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LockScreenSliderStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.history.CommandSourceResolver
import voice.core.playback.livePlaybackStateSnapshot
import voice.core.playback.overlay
import voice.core.playback.playbackFacts
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.session.search.BookSearchHandler
import voice.core.playback.session.search.BookSearchParser
import voice.core.playback.withDefaultSpeed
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
  private val lastPlaybackSpeedStore: LastPlaybackSpeedStore,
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
    return super.onMediaButtonEvent(session, controllerInfo, intent)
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
      chapterMarks(controller, mediaItems, startIndex, startPositionMs)
        ?: throw UnsupportedOperationException()
    }
  }

  private suspend fun chapterMarks(
    controller: ControllerInfo,
    mediaItems: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
  ): MediaItemsWithStartPosition? {
    // guard: The app sends all chapter marks of the book. Other apps can send any part of a book,
    // and the player plays exactly what it gets, so their items are resolved from the book.
    val first = mediaItems.firstOrNull()?.mediaId?.toMediaIdOrNull()
    if (controller.packageName == context.packageName && first is MediaId.ChapterMark) {
      return loadItems(first.bookId) { book ->
        // order: A reset can move the player while the app's playlist waits in Media3.
        val saved = mediaItemProvider.mediaItemsWithStartPosition(book)
        val requested = mediaItems.getOrNull(startIndex)?.mediaId ?: return@loadItems saved
        val resume =
          player.currentMediaItem?.mediaId == requested && player.currentPosition == startPositionMs
        val restart =
          startIndex == 0 &&
            startPositionMs == 0L &&
            player.currentBookId() == book.id &&
            player.playbackFacts().atBookEnd
        if (!resume && !restart) return@loadItems saved
        val index = saved.mediaItems.indexOfFirst { it.mediaId == requested }
        if (index < 0) saved
        else MediaItemsWithStartPosition(saved.mediaItems, index, startPositionMs)
      }
    }
    val item = mediaItems.getOrNull(startIndex) ?: mediaItems.firstOrNull() ?: return null
    // guard: the book can play already, and while it plays the stored position lags behind
    if (player.playWhenReady) positionUpdater.flushPositionNow()
    val searchQuery = item.requestMetadata.searchQuery
    val bookId =
      if (searchQuery != null) {
        val search = bookSearchParser.parse(searchQuery, item.requestMetadata.extras)
        bookSearchHandler.handle(search)?.id
      } else {
        item.mediaId.toMediaIdOrNull()?.bookId
      } ?: return null
    return loadItems(bookId) { book ->
      currentBookStoreId.updateData { bookId }
      if (searchQuery != null) mediaItemProvider.mediaItemsWithStartPosition(book)
      else mediaItemProvider.mediaItemsWithStartPosition(item.mediaId)
    }
  }

  private suspend fun loadItems(
    bookId: BookId,
    resolve: suspend (Book) -> MediaItemsWithStartPosition?,
  ): MediaItemsWithStartPosition? =
    coordinator.loadBook(bookId) {
      val book = bookRepository.get(bookId) ?: return@loadBook null
      val items = resolve(book) ?: return@loadBook null
      applySettings(book)
      // order: Media3 sets the items after the callback returns.
      coordinator.onMediaItemChanged(
        items.mediaItems.getOrNull(items.startIndex) ?: items.mediaItems.firstOrNull(),
      )
      items
    }

  private suspend fun applySettings(book: Book) {
    val content = book.withDefaultSpeed { lastPlaybackSpeedStore.data.first() }.content
    if (content.playbackSpeed != book.content.playbackSpeed) {
      // mirror: [withDefaultSpeed] only applies before the book was played, and loading it
      // marks it as played
      bookRepository.updateBook(book.id) { it.copy(playbackSpeed = content.playbackSpeed) }
    }
    player.applySettings(content)
  }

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
      if (isForPlayback) {
        loadCurrentBook() ?: throw UnsupportedOperationException()
      } else {
        val bookId = currentBookStoreId.data.first() ?: throw UnsupportedOperationException()
        val currentBook = bookRepository.get(bookId) ?: throw UnsupportedOperationException()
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

  private suspend fun loadCurrentBook(): MediaItemsWithStartPosition? {
    val bookId = currentBookStoreId.data.first() ?: return null
    return loadItems(bookId) { mediaItemProvider.mediaItemsWithStartPosition(it) }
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

    // guard: The service is exported, but the custom commands are only meant for the app's own
    // PlayerController.
    val sessionCommands =
      if (controller.packageName == context.packageName) {
        sessionCommandsWithCustomCommand()
      } else {
        ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
      }
    return ConnectionResult.accept(sessionCommands, ConnectionResult.DEFAULT_PLAYER_COMMANDS)
  }

  private fun sessionCommandsWithCustomCommand(): SessionCommands {
    return ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
      .add(SessionCommand(CustomCommand.CUSTOM_COMMAND_ACTION, Bundle.EMPTY))
      .build()
  }

  override fun onPostConnect(
    session: MediaSession,
    controller: ControllerInfo,
  ) {
    if (!session.isMediaNotificationController(controller)) return
    // platform: The notification controller's commands become the platform session's actions, which
    // the lock screen reads.
    val sessionCommands = sessionCommandsWithCustomCommand()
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
        session.setAvailableCommands(controller, sessionCommands, playerCommands)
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
    val items = loadCurrentBook() ?: return
    player.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
    player.prepare()
  }

  override fun onCustomCommand(
    session: MediaSession,
    controller: ControllerInfo,
    customCommand: SessionCommand,
    args: Bundle,
  ): ListenableFuture<SessionResult> {
    val command =
      CustomCommand.parse(customCommand, args)
        ?: return super.onCustomCommand(session, controller, customCommand, args)
    when (command) {
      is CustomCommand.SetSkipSilence -> {
        player.setSkipSilenceEnabled(command.skipSilence)
      }
      is CustomCommand.RefreshSeries -> {
        if (
          (command.id.isAudioSeries || command.id.isRemote) &&
            controller.packageName == context.packageName
        ) {
          scope.launch {
            val book =
              bookRepository.get(command.id)?.takeIf { it.content.isActive } ?: return@launch
            val live = player.livePlaybackStateSnapshot(command.id) ?: return@launch
            val atStart =
              book.position == 0L && player.currentMediaItemIndex == 0 && live.positionMs == 0L
            val atEnd = book.position == book.duration && player.playbackFacts().atBookEnd
            val current = if (atStart || atEnd) book else book.overlay(live)
            val updated = mediaItemProvider.mediaItemsWithStartPosition(current)
            if (
              updated.mediaItems.size != player.mediaItemCount ||
                updated.mediaItems.indices.any {
                  updated.mediaItems[it] != player.getMediaItemAt(it)
                }
            ) {
              player.refreshSeries(updated)
            }
          }
        }
      }
      is CustomCommand.SetGain -> {
        player.setGain(command.gain)
      }
    }

    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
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
