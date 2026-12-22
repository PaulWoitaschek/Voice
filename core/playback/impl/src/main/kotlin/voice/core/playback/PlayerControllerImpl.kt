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
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.asDeferred
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.data.isBigJump
import voice.core.data.markForPosition
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.player.VoicePlayer
import voice.core.playback.player.seekBackBy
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
  private val coordinator: PlaybackCoordinator,
  private val lastPlaybackSpeedStore: LastPlaybackSpeedStore,
) : PlayerController {

  internal val livePlayback = LivePlayback()

  private val scope = CoroutineScope(Dispatchers.Main.immediate)
  internal val connection by lazy {
    MediaControllerConnection(scope) {
      MediaController.Builder(
          context,
          SessionToken(context, ComponentName(context, PlaybackService::class.java)),
        )
        .buildAsync()
        .asDeferred()
    }
  }

  override fun setPosition(
    bookId: BookId,
    time: Long,
    id: ChapterId,
    type: ListeningEvent.Type,
  ) = withTargetBook(bookId, chapter = id) { seek(time, id, type, ListeningEvent.Source.App) }

  override fun jumpFromHistory(bookId: BookId, time: Long, id: ChapterId) =
    withTargetBook(bookId, chapter = id) { seek(time, id, type = null, ListeningEvent.Source.App) }

  override fun jumpToBookmark(bookId: BookId, time: Long, id: ChapterId) =
    setPosition(bookId, time, id, ListeningEvent.Type.BookmarkJump)

  private var opening: Job? = null

  override fun openBook(bookId: BookId) {
    opening?.cancel()
    opening = scope.launch {
      val selected = currentBookStoreId.data.first()
      if (selected == bookId || bookRepository.get(bookId)?.content?.isActive != true) return@launch
      if (livePlayback.snapshot(null)?.wantsPlayback == true) return@launch
      currentBookStoreId.updateData { if (it == selected) bookId else it }
    }
  }

  private fun withTargetBook(
    bookId: BookId,
    effect: CommandEffect = CommandEffect.Position,
    chapter: ChapterId? = null,
    action: suspend BookCommands.(switched: Boolean) -> Unit,
  ) {
    scope.launch {
      opening?.cancel()
      withBook(bookId, effect, switch = true) { selected ->
        val book = bookRepository.get(bookId) ?: return@withBook
        if (!book.content.isActive || (chapter != null && chapter !in book.content.chapters))
          return@withBook
        if (selected != bookId) select(selected, ListeningEvent.Source.App)
        if (currentBookStoreId.data.first() == bookId) action(selected != bookId)
      }
    }
  }

  override suspend fun markBook(bookId: BookId, category: BookCategory) =
    withContext(Dispatchers.Main.immediate) {
      coordinator.mark(
        bookId,
        save = { saveMark(bookId, category) == true },
        read = { bookRepository.get(bookId) },
      )
    }

  private suspend fun saveMark(bookId: BookId, category: BookCategory) = saveProgress {
    val defaultSpeed = lastPlaybackSpeedStore.data.first()
    var applied = false
    bookRepository.updateWithLastChapter(bookId) { content, last ->
      val end = last.takeIf { category == BookCategory.FINISHED }
      val now = Clock.System.now()
      val started = content.currentChapterIndex > 0 || content.positionInChapter > 0
      applied = true
      content.copy(
        currentChapter = end?.id ?: content.chapters.first(),
        positionInChapter = end?.duration ?: if (category == BookCategory.CURRENT) 1L else 0L,
        lastPlayedAt = now,
        playbackSpeed = if (content.needsDefaultSpeed) defaultSpeed else content.playbackSpeed,
        markedCompletedAt = now.takeIf { end != null },
        startedBeforeMark = end != null && started,
      )
    }
    applied
  }

  private suspend fun MediaController.pauseForSwitch(id: BookId, source: ListeningEvent.Source) {
    val loaded = currentBookId() ?: return
    if (loaded == id || !playbackFacts().wantsPlayback) return
    record(ListeningEvent.Type.Pause, source)
    if (currentBookId() == loaded) pause()
  }

  override fun pause() = withLoadedBook { it.pause() }

  override fun refreshSeries(id: BookId) =
    withLoadedBook(id) { controller ->
      controller.sendCustomCommand(CustomCommand.RefreshSeries(id))
    }

  override fun unload(id: BookId) =
    withLoadedBook(id) { controller ->
      controller.stop()
      controller.clearMediaItems()
      // platform: stop keeps playWhenReady, so the next book would start on its own
      if (controller.playWhenReady) controller.pause()
    }

  override fun skipSilence(bookId: BookId, skip: Boolean) =
    changeSettings(bookId) { setSkipSilenceEnabled(skip) }

  override fun fastForward(bookId: BookId) =
    withTargetBook(bookId) { fastForward(ListeningEvent.Source.App) }

  override fun rewind(bookId: BookId) = withTargetBook(bookId) { rewind(ListeningEvent.Source.App) }

  override fun previous(bookId: BookId) =
    executeAfterPrepare(bookId) { controller ->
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

  override fun next(bookId: BookId) =
    executeAfterPrepare(bookId) { controller ->
      val (index, positionMs) = controller.nextChapterTarget() ?: return@executeAfterPrepare
      controller.record(
        ListeningEvent.Type.ChapterChange,
        to = controller.playbackPosition(index, positionMs),
      )
      controller.seekTo(index, positionMs)
    }

  override fun playSelected(bookId: BookId, source: ListeningEvent.Source) {
    scope.launch {
      withBook(bookId) { play(source, toggle = false) }
    }
  }

  override fun resumeLoadedBook() = withLoadedBook { it.play() }

  override fun playPause(bookId: BookId) {
    scope.launch {
      if (
        coordinator.session?.player?.livePlaybackStateSnapshot(bookId)?.showsPauseButton == true
      ) {
        withLoadedBook(bookId) {
          it.record(ListeningEvent.Type.Pause)
          it.pause()
        }
      } else {
        withTargetBook(bookId) { switched ->
          play(ListeningEvent.Source.App, toggle = !switched)
        }
      }
    }
  }

  override fun playBook(bookId: BookId) =
    withTargetBook(bookId) {
      play(ListeningEvent.Source.App, toggle = false)
    }

  override fun record(
    type: ListeningEvent.Type,
    source: ListeningEvent.Source,
  ) {
    scope.launch {
      val position = livePlayback.position() ?: storedPosition() ?: return@launch
      historyRecorder.record(type, source, position)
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
    bookId: BookId,
  ): Preparation {
    if (controller.currentBookId() == bookId && !controller.playbackFacts().needsPreparation) {
      return Preparation.AlreadyLoaded
    }
    return coordinator.loadBook(bookId) {
      val book = bookRepository.get(bookId) ?: return@loadBook Preparation.NoBook
      if (currentBookStoreId.data.first() != bookId) return@loadBook Preparation.NoBook
      val sameBook = controller.currentBookId() == bookId
      val facts = controller.playbackFacts()
      if (sameBook && !facts.needsPreparation) return@loadBook Preparation.AlreadyLoaded
      val action = facts.actionForLoad(type, sameBook)
      if (action == PlaybackAction.Pause) controller.pause()
      // platform: Commands can crash Media3 while it replaces the book item with chapter marks.
      val items = mediaItemProvider.mediaItemsWithStartPosition(book)
      controller.loadForCommand(items, action, facts.useLivePosition(type))
      coordinator.onMediaItemChanged(controller.currentMediaItem)
      Preparation.Loaded
    }
  }

  override fun pauseWithRewind(rewind: Duration) = withLoadedBook { controller ->
    // order: Seeking first lets the auto rewind of the pause go back from there, instead of racing
    // with it.
    controller.seekBackBy(
      rewind = rewind,
      crossMediaItems = true,
    )
    controller.pause()
  }

  override fun setSpeed(bookId: BookId, speed: Float) =
    changeSettings(bookId) { setPlaybackSpeed(speed) }

  override fun setGain(bookId: BookId, gain: Decibel) = changeSettings(bookId) { setGain(gain) }

  private fun changeSettings(bookId: BookId, apply: VoicePlayer.() -> Unit) =
    executeAfterPrepare(bookId, CommandEffect.Settings) {
      val player = coordinator.session?.player ?: return@executeAfterPrepare
      if (
        player.currentBookId() != bookId && !player.awaitState { player.currentBookId() == bookId }
      )
        return@executeAfterPrepare
      if (coordinator.session?.player === player && player.currentBookId() == bookId) player.apply()
    }

  override fun setVolume(volume: Float) =
    withLoadedBook(effect = CommandEffect.Settings) {
      require(volume in 0F..1F)
      it.volume = volume
    }

  override suspend fun savePositionForSync(bookId: BookId) =
    withContext(Dispatchers.Main.immediate) {
      coordinator.awaitPositionSave(bookId)
      val session = coordinator.session ?: return@withContext
      val player = session.player
      if (player.currentBookId() == bookId && player.playbackFacts().wantsPlayback)
        session.positionUpdater.flushPositionNow()
    }

  override suspend fun livePlaybackState(bookId: BookId?): LivePlaybackState? =
    livePlayback.snapshot(bookId)

  override fun livePlaybackStateFlow(bookId: BookId?): Flow<LivePlaybackState?> =
    livePlayback.observe(bookId)

  private fun executeAfterPrepare(
    bookId: BookId,
    effect: CommandEffect = CommandEffect.Position,
    action: suspend (MediaController) -> Unit,
  ) {
    withTargetBook(bookId, effect) {
      val settingsOnly = effect != CommandEffect.Position && controller.currentBookId() == bookId
      if (!settingsOnly && maybePrepare(controller, null, bookId) == Preparation.NoBook)
        return@withTargetBook
      if (currentBookStoreId.data.first() == bookId && controller.currentBookId() == bookId)
        action(controller)
    }
  }

  internal suspend fun withBook(
    bookId: BookId,
    effect: CommandEffect = CommandEffect.Position,
    switch: Boolean = false,
    checkActive: Boolean = false,
    action: suspend BookCommands.(BookId?) -> Unit,
  ) = coroutineScope {
    if (!switch && coordinator.targetsAnotherBook(bookId)) return@coroutineScope
    coordinator.command(bookId, effect, currentCoroutineContext().job) { previous ->
      val selected = currentBookStoreId.data.first()
      previous?.join()
      if (!switch && selected != bookId) return@command
      if (checkActive && bookRepository.get(bookId)?.content?.isActive != true) return@command
      connection.withController { controller ->
        val current = currentBookStoreId.data.first()
        if (current == selected || current == bookId)
          BookCommands(controller, bookId).action(selected)
      }
    }
  }

  private fun withLoadedBook(
    id: BookId? = null,
    effect: CommandEffect = CommandEffect.Position,
    action: suspend (MediaController) -> Unit,
  ) {
    scope.launch {
      val bookId = livePlayback.position()?.bookId ?: return@launch
      if (id != null && id != bookId) return@launch
      coordinator.command(bookId, effect) {
        connection.withController { controller ->
          if (controller.currentBookId() == bookId) action(controller)
        }
      }
    }
  }

  internal inner class BookCommands(val controller: MediaController, val bookId: BookId) {
    suspend fun seek(
      time: Long,
      id: ChapterId,
      type: ListeningEvent.Type?,
      source: ListeningEvent.Source,
    ) {
      if (maybePrepare(controller, type, bookId) == Preparation.NoBook) return
      val book = bookRepository.get(bookId) ?: return
      if (currentBookStoreId.data.first() != bookId || controller.currentBookId() != bookId) return
      val target = book.playbackItemForPosition(id, time) ?: return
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

    suspend fun fastForward(source: ListeningEvent.Source) =
      skip(Player.COMMAND_SEEK_FORWARD, ListeningEvent.Type.SkipForward, source) {
        it.seekForward()
      }

    suspend fun rewind(source: ListeningEvent.Source) =
      skip(Player.COMMAND_SEEK_BACK, ListeningEvent.Type.SkipBack, source) { it.seekBack() }

    private suspend fun skip(
      command: Int,
      type: ListeningEvent.Type,
      source: ListeningEvent.Source,
      seek: (MediaController) -> Unit,
    ) {
      val canSeek =
        when (maybePrepare(controller, type, bookId)) {
          Preparation.NoBook -> false
          Preparation.Loaded -> controller.awaitReady(command)
          Preparation.AlreadyLoaded ->
            controller.isCommandAvailable(command) || controller.awaitReady(command)
        }
      if (
        canSeek && currentBookStoreId.data.first() == bookId && controller.currentBookId() == bookId
      ) {
        controller.record(type, source)
        seek(controller)
      }
    }

    suspend fun select(previous: BookId?, source: ListeningEvent.Source) {
      val selected = currentBookStoreId.updateData { if (it == previous) bookId else it }
      if (selected == bookId) controller.pauseForSwitch(bookId, source)
    }

    suspend fun play(source: ListeningEvent.Source, toggle: Boolean) {
      if (currentBookStoreId.data.first() != bookId) return
      // order: Reloading a finished book can change the Play button to Pause.
      val type =
        if (toggle && !controller.showsPlayButton()) ListeningEvent.Type.Pause
        else ListeningEvent.Type.Play
      val preparation = maybePrepare(controller, type, bookId)
      if (preparation == Preparation.NoBook) return
      val action =
        controller.playbackFacts().actionFor(type, stopped = preparation == Preparation.Loaded)
      if (action != PlaybackAction.Keep) controller.record(type, source)
      if (type == ListeningEvent.Type.Play) controller.play() else controller.pause()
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
internal suspend fun Player.awaitReady(command: Int): Boolean = awaitState {
  playbackState in listOf(Player.STATE_READY, Player.STATE_ENDED) && isCommandAvailable(command)
}

internal suspend fun Player.awaitState(ready: () -> Boolean): Boolean =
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
      .first { ready() }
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
