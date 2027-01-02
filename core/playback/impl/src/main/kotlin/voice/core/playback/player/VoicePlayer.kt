package voice.core.playback.player

import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import voice.core.analytics.api.Analytics
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ListeningEvent
import voice.core.data.isAudioSeries
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository
import voice.core.data.rssFeedId
import voice.core.logging.api.Logger
import voice.core.playback.AutoRewindAmountStore
import voice.core.playback.ChapterTimer
import voice.core.playback.CommandEffect
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.PlaybackAction
import voice.core.playback.SeekTimeStore
import voice.core.playback.di.PlaybackScope
import voice.core.playback.history.CommandSource
import voice.core.playback.history.CommandSourceResolver
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.loadForCommand
import voice.core.playback.misc.Decibel
import voice.core.playback.misc.VolumeGain
import voice.core.playback.needsDefaultSpeed
import voice.core.playback.nextChapterTarget
import voice.core.playback.playbackFacts
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.session.MediaId
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.bookId
import voice.core.playback.session.currentBookId
import voice.core.playback.session.playbackItemForPosition
import voice.core.playback.session.positionInMediaItem
import voice.core.playback.session.startForPlay
import voice.core.playback.session.toMediaIdOrNull
import voice.core.playback.stats.ListeningSessionRecorder
import voice.core.sleeptimer.ChapterTarget
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerState

@Inject
@SingleIn(PlaybackScope::class)
class VoicePlayer(
  private val player: ChapterMarkPlayer,
  private val repo: BookRepository,
  private val mediaItemProvider: MediaItemProvider,
  private val positionUpdater: PositionUpdater,
  private val seekTimeStore: SeekTimeStore,
  private val autoRewindAmountStore: AutoRewindAmountStore,
  private val lastPlaybackSpeedStore: LastPlaybackSpeedStore,
  private val scope: CoroutineScope,
  private val volumeGain: VolumeGain,
  private val sleepTimer: SleepTimer,
  private val chapterTimer: ChapterTimer,
  private val analytics: Analytics,
  private val historyRecorder: ListeningHistoryRecorder,
  private val commandSourceResolver: CommandSourceResolver,
  private val listeningSessionRecorder: ListeningSessionRecorder,
) : ForwardingPlayer(player) {

  private var skipSilence = false

  private val endOfChapterSleepTimerListener =
    object : Player.Listener {
      override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
      ) {
        player.setSkipSilenceEnabled(skipSilence)
      }

      override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
      ) {
        if (reason == DISCONTINUITY_REASON_AUTO_TRANSITION) {
          pauseAndDisableSleepTimerIfEndOfChapter(oldPosition.mediaItem)
        } else if (
          reason == DISCONTINUITY_REASON_SEEK &&
            !player.playWhenReady &&
            sleepTimer.state.value is SleepTimerState.Enabled.WithEndOfChapter &&
            player.playbackFacts().atBookEnd
        ) {
          val id = player.currentBookId() ?: return
          scope.launch { chapterTimer.disableFor(listOf(id)) }
        }
      }

      override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == STATE_ENDED) {
          pauseAndDisableSleepTimerIfEndOfChapter(player.currentMediaItem)
        }
      }

      private fun pauseAndDisableSleepTimerIfEndOfChapter(endedItem: MediaItem?) {
        val state = sleepTimer.state.value
        if (state !is SleepTimerState.Enabled.WithEndOfChapter) return
        val target = state.chapter
        val endedMark = endedItem?.mediaId?.toMediaIdOrNull() as? MediaId.ChapterMark
        if (target != null && !target.matches(endedMark)) {
          // product: The timer only stops at its chapter. When the book ends past that chapter,
          // the timer can never fire, so the end of the book turns it off.
          if (player.playbackState == STATE_ENDED) sleepTimer.disable()
          return
        }
        sleepTimer.disable()
        player.pause()
        historyRecorder.recordSleepTimerEnded(rewind = null) { player.playbackPosition() }
      }
    }

  /**
   * guard: Rewinds when playback actually paused, so a pause command while already paused doesn't
   * rewind again, and the pauses ExoPlayer does on its own rewind as well.
   */
  private val autoRewindListener =
    object : Player.Listener {
      override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
      ) {
        if (!playWhenReady && reason in autoRewindReasons) {
          autoRewind()
        }
      }
    }

  // platform: At the end of the book, after an error or with another book, play starts playback
  // although the player may still want to play.
  private var stopped = false

  private val playbackStateListener =
    object : Player.Listener {
      override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (playWhenReady || hasNextMediaItem() || positionUpdater.currentSkipEnd() == null) return
        val (index, time) = player.nextChapterTarget() ?: return
        // order: Correcting the duration must not cancel a later Play.
        positionUpdater.localSeek(skipEnd = player.playbackPosition(index, time))
        player.seekTo(index, time)
      }

      override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
          STATE_ENDED,
          STATE_IDLE -> stopped = true
          STATE_READY -> stopped = false
          STATE_BUFFERING -> return
        }
        applyFileCommands()
      }

      override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
        if (availableCommands.contains(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) applyFileCommands()
      }
    }

  init {
    player.addListener(endOfChapterSleepTimerListener)
    player.addListener(autoRewindListener)
    player.addListener(playbackStateListener)
    // platform: ExoPlayer adds skipped silence to the position as soon as it processes it, while
    // the audio before it still
    // plays. So the position would reach the end of the chapter, and the sleep timer would pause,
    // before its last
    // words were heard.
    player.onChapterEnding = {
      if (sleepTimer.state.value is SleepTimerState.Enabled.WithEndOfChapter) {
        player.setSkipSilenceEnabled(false)
      }
    }
  }

  // product: Next and previous from headsets, cars and watches skip instead of changing the
  // chapter, so listeners keep their
  // place.
  override fun seekToPreviousMediaItem() {
    seekBack()
  }

  override fun seekToNextMediaItem() {
    seekForward()
  }

  override fun seekToPrevious() {
    seekBack()
  }

  override fun seekToNext() {
    seekForward()
  }

  override fun seekBack() = externalSkip(ListeningEvent.Type.SkipBack)

  override fun seekForward() = externalSkip(ListeningEvent.Type.SkipForward)

  private val canSkip: Boolean
    get() = player.isCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)

  private fun externalSkip(type: ListeningEvent.Type) {
    if (!canSkip) return
    val source = commandSourceResolver.current()
    val skipAmount = seekTimeStore.value
    fileChange?.hasSkip = true
    afterReplacement { if (canSkip) skip(type, source, skipAmount) }
  }

  internal fun skipFrom(type: ListeningEvent.Type, source: ListeningEvent.Source) =
    skip(type, CommandSource(source), seekTimeStore.value)

  // order: Headset commands can reach Media3 while Room commits the replacement.
  private class FileChange {
    val commands = ArrayDeque<(Book?) -> Unit>()
    var saving = true
    var hasSkip = false
    var replacement: Book? = null
  }

  private var fileChange: FileChange? = null

  private fun afterReplacement(command: (Book?) -> Unit) {
    val pending = fileChange?.commands
    if (pending == null) command(null) else pending.add(command)
  }

  internal suspend fun replaceFiles(id: BookId, save: suspend () -> Boolean): Boolean {
    val change = FileChange()
    fileChange = change
    try {
      if (!save()) return false
      positionUpdater.applySavedPosition {
        val book = repo.get(id)?.takeIf { it.content.isActive }
        if (!scope.isActive || currentBookId() != id) return true
        change.replacement = book
        if (playWhenReady) super.setPlayWhenReady(false)
        if (book == null) {
          stop()
          clearMediaItems()
        } else {
          setBookStatus(id, book.content.status)
          val items = mediaItemProvider.mediaItemsWithStartPosition(book)
          setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
          prepare()
        }
      }
      return true
    } finally {
      if (!scope.isActive || currentBookId() != id) {
        fileChange = null
      } else {
        change.saving = false
        applyFileCommands()
      }
    }
  }

  private fun applyFileCommands() {
    val change = fileChange ?: return
    if (change.saving) return
    fileChange = null
    while (scope.isActive && change.commands.isNotEmpty()) {
      if (change.hasSkip && playbackState == STATE_BUFFERING && !canSkip) {
        fileChange = change
        return
      }
      change.commands.removeFirst()(change.replacement)
    }
  }

  private var pendingRewind: Job? = null
  private var pendingRestart: Job? = null

  internal val hasPendingSeek: Boolean
    get() =
      fileChange?.hasSkip == true ||
        pendingRewind?.isActive == true ||
        pendingRestart?.isActive == true

  private var restartOnPlay: BookId? = null

  internal fun setBookStatus(id: BookId, status: BookCategory) {
    restartOnPlay = id.takeIf { status == BookCategory.FINISHED }
  }

  internal fun cancelPendingSeeks() {
    if (fileChange?.saving == false) fileChange = null
    pendingRewind?.cancel()
    pendingRestart?.cancel()
  }

  private fun skip(
    type: ListeningEvent.Type,
    source: CommandSource?,
    skipAmount: Duration,
  ) {
    pendingRewind?.cancel()
    pendingRestart?.cancel()
    positionUpdater.localCommand()
    restartOnPlay = null
    recordCommand(source, type, player.playbackPosition())
    val facts = player.playbackFacts()
    if (facts.actionFor(type) == PlaybackAction.Pause) player.pause()
    if (facts.failed) player.prepare()
    if (type == ListeningEvent.Type.SkipBack) {
      player.seekBackBy(skipAmount, crossMediaItems = true)
      return
    }

    val currentPosition =
      player.currentPosition.takeUnless { it == C.TIME_UNSET }?.milliseconds?.coerceAtLeast(ZERO)
        ?: return
    val newPosition = currentPosition + skipAmount
    val duration = player.duration.takeUnless { it == C.TIME_UNSET }?.milliseconds ?: return
    if (newPosition >= duration) {
      val (index, time) = player.nextChapterTarget() ?: return
      seekTo(index, time, ListeningEvent.Type.SkipForward)
    } else {
      player.seekTo(newPosition.inWholeMilliseconds)
    }
  }

  override fun seekTo(positionMs: Long) {
    seekTo(currentMediaItemIndex, positionMs)
  }

  override fun seekTo(
    mediaItemIndex: Int,
    positionMs: Long,
  ) = seekTo(mediaItemIndex, positionMs, null)

  internal val bufferingForPlay: Boolean
    get() = playWhenReady && playbackState == STATE_BUFFERING

  internal fun seekTo(
    mediaItemIndex: Int,
    positionMs: Long,
    command: ListeningEvent.Type?,
  ) {
    if (fileChange?.saving == false) {
      fileChange?.hasSkip = false
      applyFileCommands()
    }
    val toEnd = command != null && mediaItemIndex == currentMediaItemIndex
    val finish = toEnd && command == ListeningEvent.Type.ChapterChange && bufferingForPlay
    // order: The seek cancels the rewind that pausing can start.
    if (finish) player.pause()
    cancelPendingSeeks()
    val source = if (command == null) commandSourceResolver.current() else null
    // platform: A paused skip can reach the end without ExoPlayer reporting STATE_ENDED.
    val skipToEnd = toEnd && !playWhenReady
    val target =
      if (fileChange != null || skipToEnd) player.playbackPosition(mediaItemIndex, positionMs)
      else null
    afterReplacement { book ->
      positionUpdater.localSeek(skipEnd = if (skipToEnd) target else null)
      restartOnPlay = null
      if (book != null) {
        if (target == null) return@afterReplacement
        val item =
          book.playbackItemForPosition(target.chapterId, target.time) ?: return@afterReplacement
        val offset = item.positionInMediaItem(target.time)
        beforeExternalSeek(item.index, offset, source)
        super.seekTo(item.index, offset)
      } else {
        beforeExternalSeek(mediaItemIndex, positionMs, source)
        super.seekTo(mediaItemIndex, positionMs)
      }
      if (finish) {
        val end = positionUpdater.currentSkipEnd() ?: return@afterReplacement
        historyRecorder.record(ListeningEvent.Type.Pause, ListeningEvent.Source.Unknown, end)
        listeningSessionRecorder.bookEnded(end.bookId)
      }
    }
  }

  // platform: Media3 asks for the default position before Play.
  override fun seekToDefaultPosition() {
    if (
      player.playbackFacts().actionFor(ListeningEvent.Type.Play, stopped) != PlaybackAction.Restart
    ) {
      pendingRewind?.cancel()
      if (fileChange == null) super.seekToDefaultPosition() else seekTo(0L)
    }
  }

  override fun seekToDefaultPosition(mediaItemIndex: Int) {
    seekTo(mediaItemIndex, 0)
  }

  private fun beforeExternalSeek(
    mediaItemIndex: Int,
    positionMs: Long,
    source: CommandSource?,
  ) {
    if (source == null) return
    val type =
      if (mediaItemIndex == currentMediaItemIndex) {
        ListeningEvent.Type.Seek
      } else {
        ListeningEvent.Type.ChapterChange
      }
    if (player.playbackFacts().actionFor(type) == PlaybackAction.Pause) player.pause()
    recordCommand(
      source = source,
      type = type,
      position = player.playbackPosition(),
      to = player.playbackPosition(mediaItemIndex, positionMs),
    )
  }

  private fun recordCommand(
    source: CommandSource?,
    type: ListeningEvent.Type,
    position: PlaybackPosition?,
    to: PlaybackPosition? = null,
  ) {
    if (source == null || position == null) return
    historyRecorder.record(
      type = type,
      source = source.source,
      position = position,
      to = to,
    )
  }

  override fun play() {
    playWhenReady = true
  }

  fun refreshSeries(items: MediaItemsWithStartPosition) {
    if (player.currentBookId()?.isRemote == true) {
      player.refreshSeries(items)
      return
    }
    cancelPendingSeeks()
    if (player.playbackFacts().needsPreparation) {
      // platform: an ended player can still have playWhenReady set
      player.pause()
      player.clearMediaItems()
    } else {
      player.refreshSeries(items)
    }
  }

  override fun clearMediaItems() {
    cancelPendingSeeks()
    super.clearMediaItems()
  }

  override fun setMediaItems(
    mediaItems: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
  ) {
    cancelPendingSeeks()
    val bookId = mediaItems.firstOrNull()?.mediaId?.toMediaIdOrNull()?.bookId
    if (bookId != player.currentBookId()) {
      positionUpdater.localCommand()
      stopped = true
      // product: A setting must not reopen a finished book or change the time used for sync.
      if (bookId != null && !playWhenReady && commandSourceResolver.current() == null) {
        positionUpdater.applySavedPosition {
          super.setMediaItems(mediaItems, startIndex, startPositionMs)
        }
        return
      }
    }
    super.setMediaItems(mediaItems, startIndex, startPositionMs)
  }

  internal fun playFrom(source: ListeningEvent.Source) = afterReplacement {
    setPlayWhenReady(true, CommandSource(source))
  }

  internal fun pauseFrom(source: ListeningEvent.Source) = afterReplacement {
    setPlayWhenReady(false, CommandSource(source))
  }

  override fun setPlayWhenReady(playWhenReady: Boolean) {
    val source = commandSourceResolver.current()
    afterReplacement { setPlayWhenReady(playWhenReady, source) }
  }

  private fun setPlayWhenReady(playWhenReady: Boolean, source: CommandSource?) {
    pendingRestart?.cancel()
    positionUpdater.localCommand()
    Logger.d("setPlayWhenReady=$playWhenReady")
    val type = if (playWhenReady) ListeningEvent.Type.Play else ListeningEvent.Type.Pause
    val action = player.playbackFacts().actionFor(type, stopped)
    if (playWhenReady && restartOnPlay != null && restartOnPlay == player.currentBookId()) {
      restartOnPlay = null
      if (action == PlaybackAction.Play) player.seekTo(0, 0)
    }
    if (action == PlaybackAction.Restart) {
      val bookId = player.currentBookId() ?: return
      pendingRestart =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
          positionUpdater.awaitSkipEndSave(bookId)
          val book = repo.get(bookId) ?: return@launch
          if (!isActive || player.playbackFacts().actionFor(type, stopped) != action) return@launch
          val items = mediaItemProvider.mediaItemsWithStartPosition(book.startForPlay())
          loadForCommand(items, action, useLivePosition = true)
          applyPlaybackCommand(type, action, source)
        }
    } else {
      applyPlaybackCommand(type, action, source)
    }
  }

  private fun applyPlaybackCommand(
    type: ListeningEvent.Type,
    action: PlaybackAction,
    source: CommandSource?,
  ) {
    val playWhenReady = type == ListeningEvent.Type.Play
    if (action != PlaybackAction.Keep) {
      // mirror: [SleepTimerImpl] already records the shake that resumes playback.
      if (!playWhenReady || source?.source != ListeningEvent.Source.SleepTimer) {
        recordCommand(source, type, player.playbackPosition())
      }
      if (playWhenReady) {
        stopped = false
        trackPlay(source?.source)
      }
    }

    if (playWhenReady) {
      updateLoadedBook(CommandEffect.Position) {
        it.copy(status = BookCategory.CURRENT, lastPlayedAt = Clock.System.now())
      }
      rememberSpeed(playbackParameters.speed)
    } else {
      analytics.event("pause")
    }
    super.setPlayWhenReady(playWhenReady)
  }

  private fun trackPlay(source: ListeningEvent.Source?) {
    val bookId = player.currentBookId() ?: return
    listeningSessionRecorder.playPressed(source)
    analytics.event(
      "play",
      mapOf(
        "volume_boost" to (volumeGain.gain > Decibel.Zero).onOff(),
        "skip_silence" to skipSilence.onOff(),
        "speed" to speedRange(playbackParameters.speed),
        "source" to source.analyticsName(),
        "book_from" to
          when {
            bookId.isRemote -> "audiobookshelf"
            bookId.rssFeedId != null -> "rss"
            bookId.isAudioSeries -> "series"
            else -> "folder"
          },
      ),
    )
  }

  private fun autoRewind() {
    // guard: Clearing a pending play request must not rewind the book.
    val facts = player.playbackFacts()
    if (facts.ended || facts.failed || restartOnPlay == player.currentBookId()) return
    if (player.currentPosition <= 0) return
    pendingRewind?.cancel()
    val rewind = autoRewindAmountStore.value
    if (rewind <= ZERO) return
    pendingRewind = scope.launch {
      // order: A jump or skip in the same turn cancels the rewind.
      yield()
      if (player.currentPosition > 0) player.seekBackBy(rewind, crossMediaItems = false)
    }
  }

  override fun pause() {
    playWhenReady = false
  }

  internal fun pauseForSleepTimer(rewind: Duration) {
    // order: The automatic rewind starts where the fade rewind ends.
    seekBackBy(rewind, crossMediaItems = true)
    pause()
    historyRecorder.recordSleepTimerEnded(pendingRewind) { playbackPosition() }
  }

  private fun updateLoadedBook(effect: CommandEffect, update: (BookContent) -> BookContent) {
    // guard: the book that plays, which can differ from the current book until the app loads that
    // one
    val bookId = player.currentBookId() ?: return
    positionUpdater.updateBook(bookId, effect, update)
  }

  internal suspend fun saveDefaultSpeed(book: Book) {
    if (!book.content.needsDefaultSpeed) return
    val speed = lastPlaybackSpeedStore.data.first()
    if (speed == book.content.playbackSpeed) return
    // order: After Play, [needsDefaultSpeed] is false even if we did not save the speed.
    repo.updateBook(book.id) { current ->
      if (current.isActive && current.needsDefaultSpeed) current.copy(playbackSpeed = speed)
      else current
    }
  }

  fun applySettings(content: BookContent) {
    setBookStatus(content.id, content.status)
    player.setPlaybackSpeed(content.playbackSpeed)
    skipSilence = content.skipSilence
    player.setSkipSilenceEnabled(content.skipSilence)
    volumeGain.gain = Decibel(content.gain)
  }

  override fun setPlaybackSpeed(speed: Float) {
    super.setPlaybackSpeed(speed)
    updateLoadedBook(CommandEffect.Settings) { it.copy(playbackSpeed = speed) }
    rememberSpeed(speed)
  }

  /** mirror: Books that were never played start at this speed, see [withDefaultSpeed]. */
  private fun rememberSpeed(speed: Float) {
    scope.launch {
      lastPlaybackSpeedStore.updateData { speed }
    }
  }

  fun setSkipSilenceEnabled(enabled: Boolean) {
    skipSilence = enabled
    updateLoadedBook(CommandEffect.Settings) { it.copy(skipSilence = enabled) }
    player.setSkipSilenceEnabled(enabled)
  }

  fun setGain(gain: Decibel) {
    volumeGain.gain = gain
    updateLoadedBook(CommandEffect.Settings) { it.copy(gain = gain.value) }
  }
}

private val autoRewindReasons =
  setOf(
    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
  )

private fun Boolean.onOff(): String = if (this) "on" else "off"

private fun ChapterTarget.matches(mark: MediaId.ChapterMark?): Boolean =
  mark != null && chapterId == mark.chapterId && startMs == mark.startMs

private fun speedRange(speed: Float): String =
  when {
    speed < 1F -> "slower"
    speed == 1F -> "1x"
    speed <= 1.5F -> "up_to_1_5x"
    else -> "faster"
  }

// compat: the listening counts on the phone are stored under these names too, so they must stay
internal fun ListeningEvent.Source?.analyticsName(): String =
  when (this) {
    ListeningEvent.Source.Widget -> "widget"
    ListeningEvent.Source.Notification -> "notification"
    ListeningEvent.Source.Headset -> "headset"
    ListeningEvent.Source.Bluetooth -> "bluetooth"
    ListeningEvent.Source.Car -> "car"
    ListeningEvent.Source.Watch -> "watch"
    ListeningEvent.Source.OtherApp,
    ListeningEvent.Source.Unknown -> "other_app"
    ListeningEvent.Source.SleepTimer -> "sleep_timer"
    ListeningEvent.Source.App,
    ListeningEvent.Source.AudioFocus,
    ListeningEvent.Source.Unplugged,
    ListeningEvent.Source.OtherDevice,
    null -> "app"
  }
