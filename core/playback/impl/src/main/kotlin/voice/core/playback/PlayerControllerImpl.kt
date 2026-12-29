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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.asDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.data.isBigJump
import voice.core.data.isStreamed
import voice.core.data.markForPosition
import voice.core.data.progressAt
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.data.withProgress
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.player.VoicePlayer
import voice.core.playback.player.disableChapterTimerFor
import voice.core.playback.player.seekBackBy
import voice.core.playback.session.MediaId
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.PlaybackItem
import voice.core.playback.session.PlaybackService
import voice.core.playback.session.currentBookId
import voice.core.playback.session.durationMs
import voice.core.playback.session.playbackItemForPosition
import voice.core.playback.session.positionInMediaItem
import voice.core.playback.session.startForPlay
import voice.core.playback.session.toMediaIdOrNull
import voice.core.sleeptimer.SleepTimer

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
  private val sleepTimer: Lazy<SleepTimer>,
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
      if (selected == bookId) return@launch
      currentBookStoreId.replaceIfCurrent(selected, bookId) {
        livePlayback.snapshot(null)?.wantsPlayback != true
      }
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
      coordinator.order.mark(
        bookId,
        save = { saveMark(bookId, category) == true },
        read = {
          if (coordinator.session?.position()?.bookId == bookId) bookRepository.get(bookId)
          else null
        },
        apply = { coordinator.session?.applyMarkIfLoaded(it) },
      )
    }

  private suspend fun saveMark(bookId: BookId, category: BookCategory) = saveProgress {
    val defaultSpeed = lastPlaybackSpeedStore.data.first()
    var applied = false
    val live =
      coordinator.session
        ?.takeIf { it.player.playbackFacts().wantsPlayback }
        ?.position()
        ?.takeIf { it.bookId == bookId }
    bookRepository.updateBook(bookId) { content ->
      if (!content.isActive) return@updateBook content
      val position =
        when {
          content.status == BookCategory.FINISHED -> BookPosition(content.chapters.first(), 0)
          live != null && live.chapterId in content.chapters ->
            BookPosition(live.chapterId, live.time)
          else -> BookPosition(content.currentChapter, content.positionInChapter)
        }
      val progress = category.progressAt(position)
      val now = Clock.System.now()
      val started = position.chapterId != content.chapters.first() || position.positionInChapter > 0
      applied = true
      content
        .withProgress(progress)
        .copy(
          lastPlayedAt = now,
          playbackSpeed = if (content.needsDefaultSpeed) defaultSpeed else content.playbackSpeed,
          markedCompletedAt = now.takeIf { category == BookCategory.FINISHED },
          startedBeforeMark = category == BookCategory.FINISHED && started,
        )
    }
    if (applied && category == BookCategory.FINISHED) {
      sleepTimer.value.disableChapterTimerFor(bookId, currentBookStoreId)
    }
    applied
  }

  private fun VoicePlayer.pauseForSwitch(id: BookId, source: ListeningEvent.Source) {
    val loaded = currentBookId() ?: return
    if (loaded == id || !playbackFacts().wantsPlayback) return
    pauseFrom(source)
  }

  override fun pause() = withLoadedBook { it.pause() }

  override fun refreshSeries(id: BookId) =
    withLoadedBook(id) { player ->
      if (!id.isStreamed) return@withLoadedBook
      val book = bookRepository.get(id)?.takeIf { it.content.isActive } ?: return@withLoadedBook
      if (coordinator.session?.player !== player) return@withLoadedBook
      val live = player.livePlaybackStateSnapshot(id) ?: return@withLoadedBook
      player.setBookStatus(id, book.content.status)
      player.refreshSeries(mediaItemProvider.mediaItemsWithStartPosition(book.overlay(live)))
    }

  override fun unload(id: BookId) =
    withLoadedBook(id) { player ->
      player.stop()
      player.clearMediaItems()
      // platform: stop keeps playWhenReady, so the next book would start on its own
      if (player.playWhenReady) player.pause()
    }

  override fun skipSilence(bookId: BookId, skip: Boolean) =
    changeSettings(bookId) { setSkipSilenceEnabled(skip) }

  override fun fastForward(bookId: BookId) =
    withTargetBook(bookId) { fastForward(ListeningEvent.Source.App) }

  override fun rewind(bookId: BookId) = withTargetBook(bookId) { rewind(ListeningEvent.Source.App) }

  override fun previous(bookId: BookId) =
    executeAfterPrepare(bookId) { player ->
      val currentIndex = player.currentMediaItemIndex
      val index = player.previousChapterIndex()
      val to = player.playbackPosition(index, 0)
      val type =
        previousJumpType(
          from = player.playbackPosition(),
          to = to,
          sameItem = index == currentIndex,
        )
      if (type != null) {
        player.record(type, to = to)
      }
      player.seekTo(index, 0)
    }

  override fun next(bookId: BookId) =
    executeAfterPrepare(bookId, forwardOnly = true) { player ->
      val (index, positionMs) = player.nextChapterTarget() ?: return@executeAfterPrepare
      player.record(
        ListeningEvent.Type.ChapterChange,
        to = player.playbackPosition(index, positionMs),
      )
      player.seekTo(index, positionMs, nextChapter = true)
    }

  override fun playSelected(bookId: BookId, source: ListeningEvent.Source) {
    scope.launch {
      withBook(bookId) { play(source, toggle = false) }
    }
  }

  override fun resumeLoadedBook() = withLoadedBook { it.playFrom(ListeningEvent.Source.SleepTimer) }

  override fun playPause(bookId: BookId) {
    scope.launch {
      if (
        coordinator.session?.player?.livePlaybackStateSnapshot(bookId)?.showsPauseButton == true
      ) {
        withLoadedBook(bookId) { it.pauseFrom(ListeningEvent.Source.App) }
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
      val live = livePlayback.position()
      val manualStart =
        type == ListeningEvent.Type.SleepTimerStarted && source == ListeningEvent.Source.App
      val position = if (manualStart) selectedPosition(live) else live ?: selectedPosition()
      historyRecorder.record(type, source, position ?: return@launch)
    }
  }

  private suspend fun VoicePlayer.record(
    type: ListeningEvent.Type,
    to: PlaybackPosition?,
  ) {
    val position = playbackPosition() ?: selectedPosition() ?: return
    historyRecorder.record(
      type = type,
      source = ListeningEvent.Source.App,
      position = position,
      to = to,
    )
  }

  private suspend fun selectedPosition(live: PlaybackPosition? = null): PlaybackPosition? {
    val bookId = currentBookStoreId.data.first() ?: return null
    if (live?.bookId == bookId) return live
    val book = bookRepository.get(bookId) ?: return null
    return PlaybackPosition(bookId, book.currentChapter.id, book.positionInChapter)
  }

  private suspend fun prepareBook(
    player: VoicePlayer,
    type: ListeningEvent.Type?,
    bookId: BookId,
    forwardOnly: Boolean = false,
    effect: CommandEffect = CommandEffect.Position,
  ): Boolean {
    if (player.currentBookId() == bookId && !player.playbackFacts().needsPreparation) {
      return true
    }
    return coordinator.loadBook(bookId) {
      val initial = bookRepository.get(bookId) ?: return@loadBook false
      if (!initial.content.isActive || currentBookStoreId.data.first() != bookId)
        return@loadBook false
      val previewSpeed =
        if (effect == CommandEffect.Settings && initial.content.needsFolderSpeed) {
          saveProgress { lastPlaybackSpeedStore.data.first() } ?: return@loadBook false
        } else {
          if (saveProgress { player.saveDefaultSpeed(initial) } == null) return@loadBook false
          null
        }
      val book = bookRepository.get(bookId)?.takeIf { it.content.isActive } ?: return@loadBook false
      if (currentBookStoreId.data.first() != bookId || coordinator.session?.player !== player)
        return@loadBook false
      val sameBook = player.currentBookId() == bookId
      val facts = player.playbackFacts()
      if (sameBook && !facts.needsPreparation) return@loadBook true
      if (forwardOnly && sameBook && facts.ended && book.content.status == BookCategory.FINISHED)
        return@loadBook false
      val action = facts.actionForLoad(type, sameBook)
      if (action == PlaybackAction.Pause) player.pause()
      val start = if (!sameBook && action == PlaybackAction.Play) book.startForPlay() else book
      val items = mediaItemProvider.mediaItemsWithStartPosition(start)
      player.applySettings(start.content, previewSpeed)
      player.loadForCommand(items, action, facts.useLivePosition(type))
      coordinator.onMediaItemChanged(player.currentMediaItem)
      true
    }
  }

  override fun pauseWithRewind(rewind: Duration) = withLoadedBook { player ->
    // order: Seeking first lets the auto rewind of the pause go back from there, instead of racing
    // with it.
    player.seekBackBy(
      rewind = rewind,
      crossMediaItems = true,
    )
    player.pause()
  }

  override fun setSpeed(bookId: BookId, speed: Float) =
    changeSettings(bookId) { setPlaybackSpeed(speed) }

  override fun setGain(bookId: BookId, gain: Decibel) = changeSettings(bookId) { setGain(gain) }

  private fun changeSettings(bookId: BookId, apply: VoicePlayer.() -> Unit) =
    executeAfterPrepare(bookId, CommandEffect.Settings) { it.apply() }

  override fun setVolume(volume: Float) =
    withLoadedBook(effect = CommandEffect.Settings) {
      require(volume in 0F..1F)
      it.volume = volume
    }

  override suspend fun savePositionForSync(bookId: BookId): Boolean =
    withContext(Dispatchers.Main.immediate) {
      coordinator.order.awaitPositionSave(bookId)
      val session = coordinator.session ?: return@withContext true
      val player = session.player
      if (player.currentBookId() != bookId) return@withContext true
      session.positionUpdater.saveForSync(player.playbackFacts().wantsPlayback)
    }

  override suspend fun livePlaybackState(bookId: BookId?): LivePlaybackState? =
    livePlayback.snapshot(bookId)

  override fun livePlaybackStateFlow(bookId: BookId?): Flow<LivePlaybackState?> =
    livePlayback.observe(bookId)

  private fun executeAfterPrepare(
    bookId: BookId,
    effect: CommandEffect = CommandEffect.Position,
    forwardOnly: Boolean = false,
    action: suspend (VoicePlayer) -> Unit,
  ) {
    withTargetBook(bookId, effect) {
      val settingsOnly = effect != CommandEffect.Position && player.currentBookId() == bookId
      if (!settingsOnly && !prepareBook(player, null, bookId, forwardOnly, effect))
        return@withTargetBook
      if (isCurrent()) action(player)
    }
  }

  internal suspend fun withBook(
    bookId: BookId,
    effect: CommandEffect = CommandEffect.Position,
    switch: Boolean = false,
    checkActive: Boolean = false,
    action: suspend BookCommands.(BookId?) -> Unit,
  ) =
    coordinator.order.command(
      bookId,
      effect,
      switch,
      selection = { currentBookStoreId.data.first() },
    ) { selected ->
      if (checkActive && bookRepository.get(bookId)?.content?.isActive != true) return@command
      connection.withController {
        val current = currentBookStoreId.data.first()
        val player = coordinator.session?.player ?: return@withController
        if (current == selected || current == bookId) BookCommands(player, bookId).action(selected)
      }
    }

  private fun withLoadedBook(
    id: BookId? = null,
    effect: CommandEffect = CommandEffect.Position,
    action: suspend (VoicePlayer) -> Unit,
  ) {
    scope.launch {
      val bookId = livePlayback.position()?.bookId ?: return@launch
      if (id != null && id != bookId) return@launch
      coordinator.order.loadedCommand(bookId, effect) {
        val player = coordinator.session?.player ?: return@loadedCommand
        if (player.currentBookId() == bookId) action(player)
      }
    }
  }

  internal inner class BookCommands(val player: VoicePlayer, val bookId: BookId) {
    suspend fun isCurrent() =
      currentBookStoreId.data.first() == bookId &&
        coordinator.session?.player === player &&
        player.currentBookId() == bookId

    suspend fun seek(
      time: Long,
      id: ChapterId,
      type: ListeningEvent.Type?,
      source: ListeningEvent.Source,
    ) {
      if (!prepareBook(player, type, bookId)) return
      val book = bookRepository.get(bookId) ?: return
      if (!isCurrent()) return
      val target = book.playbackItemForPosition(id, time) ?: return
      val offset = target.positionInMediaItem(time)
      val destination = target.mark.startMs + offset
      val from = player.playbackPosition() ?: selectedPosition()
      if (from != null) {
        historyRecorder.record(
          type = type ?: target.historyJumpType(from, destination),
          source = source,
          position = from,
          to = PlaybackPosition(bookId, id, destination),
        )
      }
      player.seekTo(target.index, offset)
    }

    suspend fun fastForward(source: ListeningEvent.Source) =
      skip(Player.COMMAND_SEEK_FORWARD, ListeningEvent.Type.SkipForward, source)

    suspend fun rewind(source: ListeningEvent.Source) =
      skip(Player.COMMAND_SEEK_BACK, ListeningEvent.Type.SkipBack, source)

    private suspend fun skip(
      command: Int,
      type: ListeningEvent.Type,
      source: ListeningEvent.Source,
    ) {
      val forwardOnly =
        source == ListeningEvent.Source.App && type == ListeningEvent.Type.SkipForward
      if (!prepareBook(player, type, bookId, forwardOnly)) return
      if (!player.isCommandAvailable(command) && !player.awaitReady(command)) return
      if (isCurrent()) player.skipFrom(type, source)
    }

    suspend fun select(previous: BookId?, source: ListeningEvent.Source) {
      val selected =
        currentBookStoreId.replaceIfCurrent(previous, bookId) {
          coordinator.session?.player === player
        }
      if (selected == bookId && coordinator.session?.player === player) {
        player.pauseForSwitch(bookId, source)
      }
    }

    suspend fun play(source: ListeningEvent.Source, toggle: Boolean) {
      if (currentBookStoreId.data.first() != bookId) return
      // order: Reloading a finished book can change the Play button to Pause.
      val type =
        if (toggle && !player.showsPlayButton()) ListeningEvent.Type.Pause
        else ListeningEvent.Type.Play
      if (!prepareBook(player, type, bookId)) return
      if (!isCurrent()) return
      if (type == ListeningEvent.Type.Play) player.playFrom(source) else player.pauseFrom(source)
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
