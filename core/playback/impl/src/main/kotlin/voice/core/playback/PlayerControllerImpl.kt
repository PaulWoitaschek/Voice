package voice.core.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.asDeferred
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.data.isBigJump
import voice.core.data.markForPosition
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.player.VoicePlayer
import voice.core.playback.player.seekBackBy
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.playstate.onMediaItemChanged
import voice.core.playback.session.CustomCommand
import voice.core.playback.session.MediaId
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.PlaybackItem
import voice.core.playback.session.PlaybackService
import voice.core.playback.session.currentBookId
import voice.core.playback.session.durationMs
import voice.core.playback.session.playbackItemForPosition
import voice.core.playback.session.positionInMediaItem
import voice.core.playback.session.sendCustomCommand
import voice.core.playback.session.toMediaIdOrNull

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class PlayerControllerImpl(
  private val context: Context,
  private val currentBookStoreId: CurrentBookStore,
  private val bookRepository: BookRepository,
  private val mediaItemProvider: MediaItemProvider,
  private val historyRecorder: ListeningHistoryRecorder,
  private val playStateManager: PlayStateManager,
) : PlayerController {

  internal var servicePlayer: VoicePlayer? = null

  private val connection by lazy {
    MediaControllerConnection {
      MediaController.Builder(
          context,
          SessionToken(context, ComponentName(context, PlaybackService::class.java)),
        )
        .buildAsync()
        .asDeferred()
    }
  }
  private val scope = CoroutineScope(Dispatchers.Main.immediate)

  override fun setPosition(
    time: Long,
    id: ChapterId,
    type: ListeningEvent.Type,
    source: ListeningEvent.Source,
  ) = seek(time, id, type, source)

  override fun jumpFromHistory(time: Long, id: ChapterId) =
    seek(time, id, type = null, source = ListeningEvent.Source.App)

  override suspend fun applyRemotePosition(position: RemotePosition): RemoteSeek =
    withContext(Dispatchers.Main.immediate) {
      val book = position.book
      val speed = position.speed
      val player = servicePlayer ?: return@withContext RemoteSeek.StoreOnly
      if (player.currentBookId() != book.id) return@withContext RemoteSeek.StoreOnly
      val commands = player.localCommands
      val controller = awaitConnect()
      if (player !== servicePlayer || commands != player.localCommands)
        return@withContext RemoteSeek.Rejected
      val from = player.playbackPosition()
      if (from == null || from.bookId != book.id || from.chapterId !in book.content.chapters)
        return@withContext RemoteSeek.StoreOnly
      // order: A local command can reach the player or the controller first.
      if (
        controller != null &&
          (!controller.showsPlayButton() || controller.playbackPosition() != from)
      )
        return@withContext RemoteSeek.Rejected
      if (!player.showsPlayButton()) return@withContext RemoteSeek.Rejected
      val pending =
        player.pendingPosition(from)?.takeIf {
          it.check(book.content, playStateManager) == RemotePositionResult.Applied
        }
      if (speed != null) {
        val previousSpeed = pending?.speed ?: book.content.playbackSpeed
        if (
          player.playbackParameters.speed != previousSpeed ||
            (controller != null && controller.playbackParameters.speed != previousSpeed)
        )
          return@withContext RemoteSeek.Rejected
      }
      // mirror: The last mark in [Chapter.chapterMarks] ends 1 ms before the file ends.
      if (
        pending == null &&
          (from.chapterId != book.content.currentChapter ||
            abs(from.time - book.content.positionInChapter) > 1)
      )
        return@withContext RemoteSeek.Rejected

      val id = position.chapterId
      val time = position.positionInChapter
      val target = book.playbackItemForPosition(id, time) ?: return@withContext RemoteSeek.Rejected
      val reload = player.playbackFacts().needsPreparation
      if (
        !reload &&
          (target.index >= player.mediaItemCount ||
            player.getMediaItemAt(target.index).mediaId.toMediaIdOrNull() != target.mediaId)
      )
        return@withContext RemoteSeek.Rejected
      val offset = target.positionInMediaItem(time)
      player.applyRemotePosition(position) jump@{
        if (pending?.chapterId == id && pending.positionInChapter == time) {
          if (speed != null) player.applyRemoteSpeed(speed)
          return@jump
        }
        historyRecorder.record(
          ListeningEvent.Type.Seek,
          ListeningEvent.Source.OtherDevice,
          from,
          PlaybackPosition(book.id, id, time),
        )
        if (reload) {
          player.pause()
          player.setMediaItems(mediaItemProvider.playbackItems(book), target.index, offset)
          player.prepare()
        } else {
          player.seekTo(target.index, offset)
        }
        if (speed != null) player.applyRemoteSpeed(speed)
      }
    }

  private fun seek(
    time: Long,
    id: ChapterId,
    type: ListeningEvent.Type?,
    source: ListeningEvent.Source,
  ) =
    executeAfterPrepare(type) { controller ->
      val bookId = currentBookStoreId.data.first() ?: return@executeAfterPrepare
      val book = bookRepository.get(bookId) ?: return@executeAfterPrepare
      val target = book.playbackItemForPosition(id, time) ?: return@executeAfterPrepare
      val from = controller.playbackPosition() ?: storedPosition()
      if (from != null) {
        historyRecorder.record(
          type = type ?: target.historyJumpType(from, time),
          source = source,
          position = from,
          to = PlaybackPosition(bookId, id, time),
        )
      }
      controller.seekTo(target.index, target.positionInMediaItem(time))
    }

  override fun pauseIfCurrentBookDifferentFrom(
    id: BookId,
    source: ListeningEvent.Source,
  ) {
    scope.launch {
      val controller = awaitConnect() ?: return@launch
      val currentBookId = controller.currentBookId()
      if (currentBookId != null && currentBookId != id) {
        if (controller.playWhenReady) {
          controller.record(ListeningEvent.Type.Pause, source)
        }
        controller.pause()
      }
    }
  }

  override fun pause() {
    scope.launch {
      awaitConnect()?.pause()
    }
  }

  override fun refreshSeries(id: BookId) {
    scope.launch {
      val controller = awaitConnect() ?: return@launch
      if (controller.currentBookId() == id)
        controller.sendCustomCommand(CustomCommand.RefreshSeries(id))
    }
  }

  override fun unload(id: BookId) {
    scope.launch {
      val controller = awaitConnect() ?: return@launch
      if (controller.currentBookId() != id) return@launch
      controller.stop()
      controller.clearMediaItems()
      // platform: stop keeps playWhenReady, so the next book would start on its own
      if (controller.playWhenReady) controller.pause()
    }
  }

  override fun skipSilence(skip: Boolean) = executeAfterPrepare { controller ->
    controller.sendCustomCommand(CustomCommand.SetSkipSilence(skip))
  }

  override fun fastForward(source: ListeningEvent.Source) =
    skip(Player.COMMAND_SEEK_FORWARD, ListeningEvent.Type.SkipForward, source) { it.seekForward() }

  override fun rewind(source: ListeningEvent.Source) =
    skip(Player.COMMAND_SEEK_BACK, ListeningEvent.Type.SkipBack, source) { it.seekBack() }

  private fun skip(
    command: Int,
    type: ListeningEvent.Type,
    source: ListeningEvent.Source,
    seek: (MediaController) -> Unit,
  ) {
    scope.launch {
      val controller = awaitConnect() ?: return@launch
      val canSeek =
        when (maybePrepare(controller, type)) {
          Preparation.NoBook -> false
          Preparation.Loaded -> controller.awaitReady(command)
          Preparation.AlreadyLoaded ->
            controller.isCommandAvailable(command) || controller.awaitReady(command)
        }
      if (canSeek) {
        controller.record(type, source)
        seek(controller)
      }
    }
  }

  override fun previous() = executeAfterPrepare { controller ->
    val currentIndex = controller.currentMediaItemIndex
    val index = controller.previousChapterIndex()
    val to = controller.playbackPosition(index, 0)
    val type =
      previousJumpType(
        from = controller.playbackPosition(),
        to = to,
        sameItem = index == currentIndex,
      )
    if (type != null) {
      controller.record(type, to = to)
    }
    controller.seekTo(index, 0)
  }

  override fun next() = executeAfterPrepare { controller ->
    val (index, positionMs) = controller.nextChapterTarget() ?: return@executeAfterPrepare
    controller.record(
      ListeningEvent.Type.ChapterChange,
      to = controller.playbackPosition(index, positionMs),
    )
    controller.seekTo(index, positionMs)
  }

  override fun play(source: ListeningEvent.Source?) = play(source, toggle = false)

  override fun playPause(source: ListeningEvent.Source) = play(source, toggle = true)

  private fun play(source: ListeningEvent.Source?, toggle: Boolean) {
    scope.launch {
      val controller = awaitConnect() ?: return@launch
      // order: Loading a finished book again makes it look as if it plays.
      val type =
        if (toggle && !controller.showsPlayButton()) ListeningEvent.Type.Pause
        else ListeningEvent.Type.Play
      val preparation = maybePrepare(controller, type)
      if (preparation == Preparation.NoBook) return@launch
      val action =
        controller.playbackFacts().actionFor(type, stopped = preparation == Preparation.Loaded)
      if (source != null && action != PlaybackAction.Keep) controller.record(type, source)
      if (type == ListeningEvent.Type.Play) controller.play() else controller.pause()
    }
  }

  override fun record(
    type: ListeningEvent.Type,
    source: ListeningEvent.Source,
  ) {
    scope.launch {
      awaitConnect()?.record(type, source)
    }
  }

  private suspend fun MediaController.record(
    type: ListeningEvent.Type,
    source: ListeningEvent.Source = ListeningEvent.Source.App,
    to: PlaybackPosition? = null,
  ) {
    val position = playbackPosition() ?: storedPosition() ?: return
    historyRecorder.record(
      type = type,
      source = source,
      position = position,
      to = to,
    )
  }

  private suspend fun storedPosition(): PlaybackPosition? {
    val bookId = currentBookStoreId.data.first() ?: return null
    val content = bookRepository.get(bookId)?.content ?: return null
    return PlaybackPosition(bookId, content.currentChapter, content.positionInChapter)
  }

  private enum class Preparation {
    NoBook,
    AlreadyLoaded,
    Loaded,
  }

  private suspend fun maybePrepare(
    controller: MediaController,
    type: ListeningEvent.Type?,
  ): Preparation {
    val bookId = currentBookStoreId.data.first() ?: return Preparation.NoBook
    if (controller.currentBookId() == bookId && !controller.playbackFacts().needsPreparation) {
      return Preparation.AlreadyLoaded
    }
    return playStateManager.loadBook(bookId) {
      val book = bookRepository.get(bookId) ?: return@loadBook Preparation.NoBook
      val sameBook = controller.currentBookId() == bookId
      val facts = controller.playbackFacts()
      if (sameBook && !facts.needsPreparation) return@loadBook Preparation.AlreadyLoaded
      val action = facts.actionFor(type)
      if (action == PlaybackAction.Pause) controller.pause()
      // platform: Commands can crash Media3 while it replaces the book item with chapter marks.
      val items = mediaItemProvider.mediaItemsWithStartPosition(book)
      val index = controller.currentMediaItemIndex
      val sameItem =
        sameBook &&
          items.mediaItems.getOrNull(index)?.mediaId == controller.currentMediaItem?.mediaId
      when {
        sameItem && action == PlaybackAction.Restart && index == items.mediaItems.lastIndex ->
          controller.setMediaItems(items.mediaItems, 0, 0)
        sameItem && facts.useLivePosition(type) ->
          controller.setMediaItems(items.mediaItems, index, controller.currentPosition)
        else -> controller.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
      }
      controller.prepare()
      playStateManager.onMediaItemChanged(controller.currentMediaItem)
      Preparation.Loaded
    }
  }

  override fun pauseWithRewind(rewind: Duration) = executeAfterPrepare { controller ->
    // order: Seeking first lets the auto rewind of the pause go back from there, instead of racing
    // with it.
    controller.seekBackBy(
      rewind = rewind,
      crossMediaItems = true,
    )
    controller.pause()
  }

  override fun setSpeed(speed: Float) = executeAfterPrepare { controller ->
    controller.setPlaybackSpeed(speed)
  }

  override fun setGain(gain: Decibel) = executeAfterPrepare { controller ->
    controller.sendCustomCommand(CustomCommand.SetGain(gain))
  }

  override fun setVolume(volume: Float) = executeAfterPrepare {
    require(volume in 0F..1F)
    it.volume = volume
  }

  // platform: the controller only answers on the main thread
  override suspend fun livePlaybackState(bookId: BookId?): LivePlaybackState? =
    withContext(Dispatchers.Main.immediate) {
      val controller = awaitConnect() ?: return@withContext null
      controller.livePlaybackStateSnapshot(bookId)
    }

  override fun livePlaybackStateFlow(bookId: BookId?): Flow<LivePlaybackState?> = callbackFlow {
    val controller = awaitConnect()
    if (controller == null) {
      trySend(null)
      close()
      return@callbackFlow
    }

    fun emitSnapshot() {
      trySend(controller.livePlaybackStateSnapshot(bookId))
    }

    var tickJob: Job? = null
    fun updateTicking() {
      if (!controller.isPlaying) {
        tickJob?.cancel()
        return
      }
      if (tickJob?.isActive == true) {
        return
      }
      tickJob = launch {
        while (isActive) {
          delay(250.milliseconds)
          emitSnapshot()
        }
      }
    }

    val listener =
      object : Player.Listener {
        override fun onEvents(
          player: Player,
          events: Player.Events,
        ) {
          if (
            events.containsAny(
              Player.EVENT_IS_PLAYING_CHANGED,
              Player.EVENT_PLAY_WHEN_READY_CHANGED,
              Player.EVENT_MEDIA_ITEM_TRANSITION,
              Player.EVENT_PLAYBACK_STATE_CHANGED,
            )
          ) {
            emitSnapshot()
            updateTicking()
          }
          if (
            events.containsAny(
              Player.EVENT_POSITION_DISCONTINUITY,
              Player.EVENT_PLAYER_ERROR,
              Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
            )
          ) {
            emitSnapshot()
          }
        }
      }

    controller.addListener(listener)
    emitSnapshot()
    updateTicking()
    awaitClose {
      tickJob?.cancel()
      controller.removeListener(listener)
    }
  }

  private inline fun executeAfterPrepare(
    type: ListeningEvent.Type? = null,
    crossinline action: suspend (MediaController) -> Unit,
  ) {
    scope.launch {
      val controller = awaitConnect() ?: return@launch
      if (maybePrepare(controller, type) != Preparation.NoBook) {
        action(controller)
      }
    }
  }

  @IgnorableReturnValue
  internal suspend fun awaitConnect(): MediaController? {
    return try {
      connection.get().await()
    } catch (e: Exception) {
      if (e is CancellationException) currentCoroutineContext().ensureActive()
      Logger.w(e, "Error while connecting to media controller")
      null
    }
  }
}

internal fun PlaybackItem.historyJumpType(
  from: PlaybackPosition,
  time: Long,
): ListeningEvent.Type =
  when {
    isBigJump(from.chapterId, from.time, chapter.id, time) -> ListeningEvent.Type.Seek
    chapter.markForPosition(from.time) != mark -> ListeningEvent.Type.ChapterChange
    else -> ListeningEvent.Type.Seek
  }

// platform: A book that Voice just loaded can't seek before it is ready, and the session drops a
// skip until then. The controller can still show the seek commands of the book it held before.
internal suspend fun Player.awaitReady(command: Int): Boolean =
  withTimeoutOrNull(5.seconds) {
    callbackFlow {
      val listener =
        object : Player.Listener {
          override fun onEvents(
            player: Player,
            events: Player.Events,
          ) {
            trySend(Unit)
          }
        }
      addListener(listener)
      send(Unit)
      awaitClose { removeListener(listener) }
    }
      .first {
        playbackState in listOf(Player.STATE_READY, Player.STATE_ENDED) &&
          isCommandAvailable(command)
      }
  } != null

/**
 * product: Skipping back restarts the current chapter when it already played for a while, or when
 * there is no chapter before it. That is only a seek, so it can be undone only when it goes back
 * far enough. Returns null when playback is already where it would go, or when it's not known where
 * it goes.
 */
internal fun previousJumpType(
  from: PlaybackPosition?,
  to: PlaybackPosition?,
  sameItem: Boolean,
): ListeningEvent.Type? =
  when {
    to == null || to == from -> null
    sameItem -> ListeningEvent.Type.Seek
    else -> ListeningEvent.Type.ChapterChange
  }

internal fun Player.nextChapterTarget(): Pair<Int, Long>? {
  val nextIndex = nextMediaItemIndex
  if (nextIndex != C.INDEX_UNSET) return nextIndex to 0L
  // platform: Not the duration of the player: right after the book is loaded, it isn't known yet.
  val mark = currentMediaItem?.mediaId?.toMediaIdOrNull() as? MediaId.ChapterMark ?: return null
  if (currentPosition >= mark.durationMs) return null
  return currentMediaItemIndex to mark.durationMs
}

// platform: the rule of Media3's seekToPrevious, which VoicePlayer turns into a skip
internal fun Player.previousChapterIndex(): Int {
  if (currentPosition > maxSeekToPreviousPosition) return currentMediaItemIndex
  return previousMediaItemIndex.takeUnless { it == C.INDEX_UNSET } ?: currentMediaItemIndex
}
