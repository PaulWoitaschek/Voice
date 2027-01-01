package voice.features.playbackScreen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.ServerLibrary
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.Bookmark
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.data.category
import voice.core.data.displayName
import voice.core.data.durationMs
import voice.core.data.isRemote
import voice.core.data.markForPosition
import voice.core.data.nextInSeries
import voice.core.data.repo.BookRepository
import voice.core.data.repo.BookmarkRepo
import voice.core.data.rssFeedId
import voice.core.data.seriesLine
import voice.core.freebooks.AudioSeriesRefresh
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.FreeBooksExperiment
import voice.core.kioskmode.KioskModeDemoData
import voice.core.kioskmode.KioskModeFeatureFlag
import voice.core.playback.CurrentBookResolver
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.PlayerController
import voice.core.playback.SeekTimeStore
import voice.core.playback.history.Jump
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.misc.Decibel
import voice.core.playback.overlay
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.withDefaultSpeed
import voice.core.sleeptimer.ChapterTarget
import voice.core.sleeptimer.SleepTimer
import voice.core.sleeptimer.SleepTimerMode
import voice.core.sleeptimer.SleepTimerMode.TimedWithDuration
import voice.core.sleeptimer.SleepTimerPreferenceStore
import voice.core.sleeptimer.SleepTimerState
import voice.core.sleeptimer.chapterTimerLeft
import voice.core.ui.formatTime
import voice.features.playbackScreen.batteryOptimization.BatteryOptimization
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@AssistedInject
class BookPlayViewModel(
  private val bookRepository: BookRepository,
  private val currentBookResolver: CurrentBookResolver,
  private val player: PlayerController,
  private val sleepTimer: SleepTimer,
  private val playStateManager: PlayStateManager,
  private val navigator: Navigator,
  private val bookmarkRepository: BookmarkRepo,
  private val volumeGainFormatter: VolumeGainFormatter,
  private val batteryOptimization: BatteryOptimization,
  private val dispatcherProvider: DispatcherProvider,
  private val sleepTimerPreferenceStore: SleepTimerPreferenceStore,
  private val seekTimeStore: SeekTimeStore,
  private val kioskModeFeatureFlag: KioskModeFeatureFlag,
  private val historyRecorder: ListeningHistoryRecorder,
  private val clock: Clock,
  private val serverLibrary: ServerLibrary,
  private val lastPlaybackSpeedStore: LastPlaybackSpeedStore,
  private val playerTimesStore: PlayerTimesStore,
  private val analytics: Analytics,
  private val audioSeriesRefresh: AudioSeriesRefresh,
  private val freeBookLibrary: FreeBookLibrary,
  private val freeBooksExperiment: FreeBooksExperiment,
  @Assisted private val bookId: BookId,
) {

  private val scope = MainScope(dispatcherProvider)

  private val viewEffectChannel = Channel<BookPlayViewEffect>(Channel.UNLIMITED)
  internal val viewEffects: Flow<BookPlayViewEffect> = viewEffectChannel.receiveAsFlow()

  internal val dialogState: State<BookPlayDialogViewState?>
    field = mutableStateOf<BookPlayDialogViewState?>(null)

  init {
    player.openBook(bookId)
    if (bookId.isRemote) serverLibrary.refreshBook(bookId)
    scope.launch { audioSeriesRefresh.refresh(bookId) }
  }

  @Composable
  fun viewState(): BookPlayViewState? {
    val kioskMode = remember { kioskModeFeatureFlag.get() }
    if (kioskMode) return kioskModeViewState()

    val defaultSpeed = remember { lastPlaybackSpeedStore.data }.collectAsState(initial = null).value
    val times =
      remember { playerTimesStore.data }.collectAsState(initial = null).value ?: return null
    val persistedBook =
      remember(bookId) {
          bookRepository.flow(bookId).filterNotNull()
        }
        .collectAsState(initial = null)
        .value
        ?.withDefaultSpeed { defaultSpeed ?: return null } ?: return null

    val livePlaybackState =
      remember(bookId) { player.livePlaybackStateFlow(bookId) }
        .collectAsStateWithLifecycle(null)
        .value
    val managerPlayState by remember {
      playStateManager.playStateFlow
    }
      .collectAsState()

    val book = livePlaybackState?.let(persistedBook::overlay) ?: persistedBook
    val showsPauseButton =
      livePlaybackState?.showsPauseButton
        ?: (managerPlayState == PlayStateManager.PlayState.Playing(bookId))

    val currentMark = book.currentMark
    val positionInCurrentMark =
      if (showsPauseButton && currentMark.durationMs > 0) {
        val relativePosition = book.positionInChapter - currentMark.startMs
        relativePosition.coerceIn(0L, currentMark.durationMs)
      } else {
        book.positionInChapter - currentMark.startMs
      }

    val sleepTime = remember { sleepTimer.state }.collectAsState().value
    val skipAmount =
      remember { seekTimeStore.data }.collectAsState(initial = null).value ?: DEFAULT_SKIP_AMOUNT
    val chapterCount = book.chapters.sumOf { it.chapterMarks.count() }
    LaunchedEffect(
      book.chapters,
      dialogState.value is BookPlayDialogViewState.SelectChapterDialog,
    ) {
      if (dialogState.value is BookPlayDialogViewState.SelectChapterDialog) {
        dialogState.value = book.chapterDialog(chapterCount)
      }
    }
    val hasMoreThanOneChapter = chapterCount > 1
    val chapterNumber =
      book.chapters.take(book.currentChapterIndex).sumOf { it.chapterMarks.count() } +
        book.currentChapter.chapterMarks.indexOf(currentMark) +
        1
    val lastJump = remember { historyRecorder.lastJump }.collectAsState().value
    val unavailableBooks = remember {
      serverLibrary.unavailableBooks
    }
      .collectAsState(initial = emptySet())
      .value
    return BookPlayViewState(
      sleepTimerState = sleepTime.toViewState(book),
      playing = showsPauseButton,
      playbackFailure = livePlaybackState?.failure,
      title = book.name,
      author = book.author,
      showPreviousNextButtons = hasMoreThanOneChapter,
      chapterStart = PlaybackPosition(bookId, book.currentChapter.id, currentMark.startMs),
      chapterName = currentMark.displayName(chapterNumber, chapterCount),
      duration = currentMark.durationMs.milliseconds,
      playedTime = positionInCurrentMark.milliseconds,
      cover = book.coverUrl,
      skipSilence = book.content.skipSilence,
      playbackSpeed = book.content.playbackSpeed,
      volumeBoostActive = book.content.gain > 0F,
      chapterNumber = chapterNumber.coerceAtLeast(1),
      chapterCount = chapterCount,
      bookPlayedTime = book.position.coerceIn(0L, book.duration).milliseconds,
      bookDuration = book.duration.milliseconds,
      chapterSegments = book.chapterSegments(),
      skipAmount = skipAmount,
      jumpBack = lastJump?.let { jumpBackViewState(book, it, chapterNumber) },
      unavailable = book.id in unavailableBooks,
      endAction =
        if (book.category == BookCategory.FINISHED && !showsPauseButton) {
          endAction(book, managerPlayState, unavailableBooks)
        } else null,
      times = times,
    )
  }

  private data class NextBook(val book: Book?)

  @Composable
  private fun endAction(
    book: Book,
    playState: PlayStateManager.PlayState,
    unavailableBooks: Set<BookId>,
  ): BookPlayViewState.EndAction? {
    val result =
      remember {
          bookRepository
            .flow()
            .map { books -> NextBook(books.find { it.id == bookId }?.let(books::nextInSeries)) }
            .flowOn(dispatcherProvider.io)
        }
        .collectAsState(initial = null)
        .value ?: return null
    val next = result.book
    if (next != null) {
      if (playState == PlayStateManager.PlayState.Playing(next.id)) return null
      return BookPlayViewState.UpNextViewState(
        id = next.id,
        title = next.name,
        series = next.seriesLine,
        cover = next.coverUrl,
        unavailable = next.id in unavailableBooks,
      )
    }
    if (bookId.rssFeedId == null) return null
    if (!freeBooksExperiment.inTestGroup.collectAsState(false).value) return null
    val title =
      remember(book.content.chapters) { freeBookLibrary.moreFromFeed(book.content) }
        .collectAsState(initial = null)
        .value
    return title?.let { BookPlayViewState.MoreFromFeed(it) }
  }

  private fun jumpBackViewState(
    book: Book,
    jump: Jump,
    currentChapterNumber: Int,
  ): BookPlayViewState.JumpBackViewState? {
    if (jump.from.bookId != book.id) return null
    val chapterIndex = book.chapters.indexOfFirst { it.id == jump.from.chapterId }
    if (chapterIndex == -1) return null
    val chapter = book.chapters[chapterIndex]
    val mark = chapter.markForPosition(jump.from.time)
    val number =
      book.chapters.take(chapterIndex).sumOf { it.chapterMarks.count() } +
        chapter.chapterMarks.indexOf(mark) +
        1
    return BookPlayViewState.JumpBackViewState(
      id = jump.at.toEpochMilliseconds(),
      time = formatTime(jump.from.time - mark.startMs, mark.durationMs),
      chapterNumber = number.takeIf { it != currentChapterNumber },
      elapsed = (clock.now() - jump.at).coerceAtLeast(Duration.ZERO),
    )
  }

  private fun kioskModeViewState(): BookPlayViewState {
    val currentlyPlaying = KioskModeDemoData.currentlyPlaying
    val book = KioskModeDemoData.currentlyPlayingBook
    return BookPlayViewState(
      sleepTimerState = BookPlayViewState.SleepTimerViewState.Disabled,
      playing = true,
      title = currentlyPlaying.title,
      author = currentlyPlaying.author,
      showPreviousNextButtons = true,
      chapterStart = PlaybackPosition(bookId, ChapterId(bookId.value), 0L),
      chapterName = currentlyPlaying.chapter,
      duration = 14.hours + 27.minutes,
      playedTime = 10.hours + 24.minutes,
      cover = book.coverUrl,
      skipSilence = false,
      playbackSpeed = 1F,
      volumeBoostActive = false,
      chapterNumber = 12,
      chapterCount = 24,
      bookPlayedTime = 10.hours + 24.minutes + 18.seconds,
      bookDuration = 14.hours + 27.minutes + 33.seconds,
      chapterSegments = List(24) { 1F / 24 },
      skipAmount = DEFAULT_SKIP_AMOUNT,
      jumpBack = null,
    )
  }

  fun onTimesChange(change: (PlayerTimes) -> PlayerTimes) {
    scope.launch { playerTimesStore.updateData(change) }
  }

  fun dismissDialog() {
    dialogState.value = null
  }

  fun incrementSleepTime() {
    updateSleepTimeViewState {
      val newTime = it.customSleepTime + 1.minutes
      sleepTimerPreferenceStore.updateData { preference ->
        preference.copy(duration = newTime, autoSleepDuration = newTime)
      }
      SleepTimerViewState(newTime)
    }
  }

  fun decrementSleepTime() {
    updateSleepTimeViewState {
      val newTime = (it.customSleepTime - 1.minutes).coerceAtLeast(1.minutes)
      sleepTimerPreferenceStore.updateData { preference ->
        preference.copy(duration = newTime, autoSleepDuration = newTime)
      }
      SleepTimerViewState(newTime)
    }
  }

  fun onAcceptSleepTime(time: Duration) {
    updateSleepTimeViewState {
      sleepTimer.enable(TimedWithDuration(time))
      sleepTimerPreferenceStore.updateData { it.copy(autoSleepDuration = time) }
      null
    }
  }

  fun onAcceptSleepAtEndOfChapter() {
    updateSleepTimeViewState {
      sleepTimer.enable(SleepTimerMode.EndOfChapter())
      null
    }
  }

  fun onPickSleepChapter() {
    scope.launch {
      val book = currentBook() ?: return@launch
      val chapterCount = book.chapters.sumOf { it.chapterMarks.count() }
      dialogState.value = book.sleepChapterDialog(chapterCount)
    }
  }

  fun onSleepChapterClick(start: PlaybackPosition) {
    val dialog = dialogState.value as? BookPlayDialogViewState.SleepChapterDialog ?: return
    if (dialog.items.none { it.start == start }) return
    sleepTimer.enable(
      SleepTimerMode.EndOfChapter(ChapterTarget(chapterId = start.chapterId, startMs = start.time)),
    )
    dialogState.value = null
  }

  fun dismissSleepChapterDialog() {
    scope.launch {
      val customSleepTime = sleepTimerPreferenceStore.data.first().duration
      dialogState.value = BookPlayDialogViewState.SleepTimer(SleepTimerViewState(customSleepTime))
    }
  }

  private fun updateSleepTimeViewState(
    update: suspend (SleepTimerViewState) -> SleepTimerViewState?,
  ) {
    scope.launch {
      val current = dialogState.value
      val updated: SleepTimerViewState? =
        if (current is BookPlayDialogViewState.SleepTimer) {
          update(current.viewState)
        } else {
          update(SleepTimerViewState(sleepTimerPreferenceStore.data.first().duration))
        }
      dialogState.value = updated?.let(BookPlayDialogViewState::SleepTimer)
    }
  }

  fun onPlaybackSpeedChanged(speed: Float) {
    dialogState.value = BookPlayDialogViewState.SpeedDialog(speed)
    player.setSpeed(bookId, speed)
  }

  fun onVolumeGainChanged(gain: Decibel) {
    dialogState.value = volumeGainDialogViewState(gain)
    player.setGain(bookId, gain)
  }

  fun next() {
    player.next(bookId)
  }

  fun previous() {
    player.previous(bookId)
  }

  fun playPause() {
    val startsPlaying = playStateManager.playState != PlayStateManager.PlayState.Playing(bookId)
    player.playPause(bookId)
    if (startsPlaying) {
      scope.launch {
        if (batteryOptimization.shouldRequest()) {
          viewEffectChannel.trySend(BookPlayViewEffect.RequestIgnoreBatteryOptimization)
          batteryOptimization.onBatteryOptimizationsRequested()
        }
      }
    }
  }

  fun rewind() {
    player.rewind(bookId)
  }

  fun onMoreFromFeedClick() {
    val sourceId = bookId.rssFeedId ?: return
    scope.launch {
      if (freeBooksExperiment.inTestGroup.first()) {
        navigator.goTo(Destination.AddRssFeed(Origin.Default, sourceId = sourceId))
      }
    }
  }

  fun onUpNextClick(id: BookId) {
    player.playBook(id)
    navigator.goTo(Destination.Playback(id))
    navigator.remove(Destination.Playback(bookId))
  }

  fun fastForward() {
    player.fastForward(bookId)
  }

  fun onCloseClick() {
    navigator.goBack()
  }

  fun onBookActionsClick() {
    navigator.goTo(Destination.BookActions(bookId))
  }

  fun onAuthorClick(author: String) {
    navigator.goTo(Destination.Author(author))
  }

  fun onCurrentChapterClick() {
    if (kioskModeFeatureFlag.get()) return
    dialogState.value = BookPlayDialogViewState.SelectChapterDialog(emptyList())
  }

  fun onChapterClick(target: PlaybackPosition) {
    val dialog = dialogState.value as? BookPlayDialogViewState.SelectChapterDialog ?: return
    if (dialog.items.none { it.start == target }) return
    player.setPosition(bookId, target.time, target.chapterId, ListeningEvent.Type.ChapterChange)
    dialogState.value = null
  }

  fun onPlaybackSpeedIconClick() {
    scope.launch {
      val playbackSpeed =
        currentBook()
          ?.withDefaultSpeed { lastPlaybackSpeedStore.data.first() }
          ?.content
          ?.playbackSpeed ?: return@launch
      dialogState.value = BookPlayDialogViewState.SpeedDialog(playbackSpeed)
    }
  }

  fun onVolumeGainIconClick() {
    scope.launch {
      val content = currentBook()?.content ?: return@launch
      dialogState.value = volumeGainDialogViewState(Decibel(content.gain))
    }
  }

  private fun volumeGainDialogViewState(gain: Decibel): BookPlayDialogViewState.VolumeGainDialog {
    return BookPlayDialogViewState.VolumeGainDialog(
      gain = gain,
      maxGain = MAX_VOLUME_GAIN,
      valueFormatted = volumeGainFormatter.format(gain),
    )
  }

  fun onBookmarkClick() {
    navigator.goTo(Destination.Bookmarks(bookId))
  }

  fun onBookmarkLongClick() {
    scope.launch {
      val book = currentBook() ?: return@launch
      val bookmark =
        bookmarkRepository.addBookmarkAtBookPosition(
          book = book,
          title = null,
        )
      analytics.event("bookmark_saved", mapOf("from" to "player"))
      viewEffectChannel.trySend(BookPlayViewEffect.BookmarkAdded(bookmark.id))
    }
  }

  internal fun onAddBookmarkNote(id: Bookmark.Id) {
    navigator.goTo(Destination.Bookmarks(bookId, editBookmarkId = id.value.toString()))
  }

  fun onJumpBackClick(id: Long) {
    val jump = jump(id) ?: return
    player.setPosition(bookId, jump.from.time, jump.from.chapterId, ListeningEvent.Type.JumpBack)
  }

  fun onJumpBackExpire(id: Long) {
    val jump = jump(id) ?: return
    historyRecorder.clearJump(jump)
  }

  private fun jump(id: Long): Jump? =
    historyRecorder.lastJump.value?.takeIf { it.at.toEpochMilliseconds() == id }

  fun seekTo(start: PlaybackPosition, position: Duration) {
    player.setPosition(bookId, start.time + position.inWholeMilliseconds, start.chapterId)
  }

  fun toggleSleepTimer() {
    scope.launch {
      if (sleepTimer.state.value.enabled) {
        sleepTimer.disable()
        dialogState.value = null
      } else {
        dialogState.value =
          BookPlayDialogViewState.SleepTimer(
            viewState =
              SleepTimerViewState(
                customSleepTime = sleepTimerPreferenceStore.data.first().duration,
              ),
          )
      }
    }
  }

  fun onBatteryOptimizationRequested() {
    navigator.goTo(Destination.BatteryOptimization)
  }

  fun skipSilence(skip: Boolean) {
    player.skipSilence(bookId, skip)
  }

  private suspend fun currentBook(): Book? {
    return currentBookResolver.book(bookId)
  }

  @AssistedFactory
  interface Factory {
    fun create(bookId: BookId): BookPlayViewModel
  }
}

private val DEFAULT_SKIP_AMOUNT = 20.seconds

private val MAX_VOLUME_GAIN = Decibel(9F)

private fun Book.chapterItems(
  chapterCount: Int,
): List<BookPlayDialogViewState.SelectChapterDialog.ItemViewState> {
  val items = buildList {
    var offset = 0L
    chapters.forEach { chapter ->
      chapter.chapterMarks.forEach { mark ->
        val number = size + 1
        add(
          BookPlayDialogViewState.SelectChapterDialog.ItemViewState(
            start = PlaybackPosition(id, chapter.id, mark.startMs),
            number = number,
            name = mark.displayName(number, chapterCount),
            time = formatTime(offset + mark.startMs),
          ),
        )
      }
      offset += chapter.duration
    }
  }
  return items
}

private fun Book.chapterDialog(chapterCount: Int): BookPlayDialogViewState.SelectChapterDialog =
  BookPlayDialogViewState.SelectChapterDialog(chapterItems(chapterCount))

private fun Book.sleepChapterDialog(
  chapterCount: Int,
): BookPlayDialogViewState.SleepChapterDialog =
  BookPlayDialogViewState.SleepChapterDialog(chapterItems(chapterCount))

private fun Book.chapterSegments(): List<Float> {
  if (duration <= 0L) return emptyList()
  return chapters.flatMap { chapter ->
    chapter.chapterMarks.map { mark -> mark.durationMs.toFloat() / duration }
  }
}

private fun SleepTimerState.toViewState(book: Book): BookPlayViewState.SleepTimerViewState =
  when (this) {
    SleepTimerState.Disabled -> BookPlayViewState.SleepTimerViewState.Disabled
    is SleepTimerState.Enabled.WithDuration ->
      BookPlayViewState.SleepTimerViewState.Enabled.WithDuration(this.leftDuration)
    is SleepTimerState.Enabled.WithEndOfChapter ->
      BookPlayViewState.SleepTimerViewState.Enabled.WithEndOfChapter(chapterTimerLeft(book))
  }
