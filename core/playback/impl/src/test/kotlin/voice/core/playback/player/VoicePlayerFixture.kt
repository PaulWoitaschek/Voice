package voice.core.playback.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.spyk
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ChapterMark
import voice.core.data.ListeningEvent
import voice.core.data.MarkData
import voice.core.data.ReadingProgress
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ListeningHistoryRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.AutoRewindAmountStore
import voice.core.playback.ChapterTimer
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LoadedBookProgress
import voice.core.playback.MediaControllerConnection
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.RemotePosition
import voice.core.playback.RemoteProgress
import voice.core.playback.RemoteProgressImpl
import voice.core.playback.SeekTimeStore
import voice.core.playback.history.CommandSource
import voice.core.playback.history.CommandSourceResolver
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.misc.VolumeGain
import voice.core.playback.misc.VolumeGainSetter
import voice.core.playback.nextChapterTarget
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.session.ActivePlayback
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.realChapterId
import voice.core.playback.session.search.book
import voice.core.playback.session.toMediaIdOrNull
import voice.core.playback.stats.ListeningSessionRecorder
import voice.core.playback.stats.ListeningTallyRecorder
import voice.core.playback.stats.MemoryListeningStatsRepo
import voice.core.store.Store

@RunWith(AndroidJUnit4::class)
internal abstract class VoicePlayerFixture(
  playerContext: CoroutineContext = EmptyCoroutineContext,
) {

  protected val seekTimeStore = spyk(Store(2.seconds))
  protected val autoRewindAmountStore = spyk(Store(2.seconds))
  protected val lastPlaybackSpeedStore = Store(1F)
  protected var seekable = true
  protected val fileDurations = mutableMapOf<ChapterId, Long>()
  protected var holdLastFile = false
  protected lateinit var lastSource: FakeMediaSource

  protected val internalPlayer =
    TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
      .setMaxSeekToPreviousPositionMs(2_000)
      .setMediaSourceFactory(
        mockk {
          every { createMediaSource(any()) } answers
            {
              val mediaItem = arg<MediaItem>(0)
              val mediaId = mediaItem.mediaId
              val chapter =
                currentBook.chapters.single {
                  it.id == mediaId.toMediaIdOrNull()!!.realChapterId
                }
              FakeMediaSource(
                  FakeTimeline(
                    FakeTimeline.TimelineWindowDefinition.Builder()
                      .setPeriodCount(1)
                      .setSeekable(seekable)
                      .setDurationUs(
                        TimeUnit.MILLISECONDS.toMicros(
                          fileDurations[chapter.id] ?: chapter.duration,
                        ),
                      )
                      .setMediaItem(mediaItem)
                      .build(),
                  ),
                )
                .also { source ->
                  if (holdLastFile && chapter == currentBook.chapters.last()) {
                    source.setAllowPreparation(false)
                    lastSource = source
                  }
                }
            }
        },
      )
      .build()

  protected val scope = TestScope()
  protected val mediaItemProvider =
    spyk(
      MediaItemProvider(
        mockk(),
        ApplicationProvider.getApplicationContext(),
        mockk(relaxed = true),
        mockk(),
      ),
    )
  protected val bookId = BookId(Uuid.random().toString())
  protected val currentBookStore = Store<BookId?>(bookId)
  protected var beforeSelection: () -> Unit = {}
  protected lateinit var currentBook: Book
  protected val sleepTimer = FakeSleepTimer()
  private val chapterTimer =
    ChapterTimer(
      lazyOf(sleepTimer),
      CurrentBookStore(currentBookStore) { true },
      DispatcherProvider(mainImmediate = playerContext),
    )
  protected val historyEvents = mutableListOf<ListeningEvent>()
  private val historyRepo =
    mockk<ListeningHistoryRepo> {
      coEvery { add(capture(historyEvents)) } just Runs
    }
  protected val plays = mutableListOf<Map<String, String>>()
  protected val analytics =
    mockk<Analytics>(relaxUnitFun = true) {
      every { event("play", capture(plays)) } just Runs
    }
  private val chapterMarkPlayer = ChapterMarkPlayer(internalPlayer)
  protected val commandSourceResolver =
    mockk<CommandSourceResolver> { every { current() } returns null }
  protected val clock =
    object : Clock {
      override fun now(): Instant = Instant.parse("2026-10-07T10:00:00Z")
    }
  protected val statsRepo = MemoryListeningStatsRepo()
  protected val historyRecorder =
    ListeningHistoryRecorder(
      repo = historyRepo,
      clock = clock,
      scope = scope,
      tally =
        ListeningTallyRecorder(
          repo = statsRepo,
          clock = clock,
          zone = { ZoneId.of("Europe/Berlin") },
          scope = scope,
        ),
    )
  protected val playPlaces = mutableListOf<ListeningEvent.Source?>()
  private val listeningSessionRecorder =
    mockk<ListeningSessionRecorder> {
      every { playPressed(captureNullable(playPlaces)) } just Runs
    }
  protected val repository =
    mockk<BookRepository> {
      coEvery { get(bookId) } answers { currentBook }
      coEvery { updateBook(any(), any()) } answers
        {
          currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
        }
    }
  private val playState = PlayStateManager()
  protected val coordinator = PlaybackCoordinator(playState, historyRecorder)
  protected val loadedProgress = LoadedBookProgress(repository, coordinator)
  protected val remoteProgress =
    RemoteProgressImpl(
      repository,
      coordinator,
      loadedProgress,
      LastPlaybackSpeedStore(lastPlaybackSpeedStore),
      chapterTimer,
    )
  protected val updater = PositionUpdater(repository, scope.backgroundScope, playState, coordinator)
  protected lateinit var session: MediaSession
  protected lateinit var sessionController: MediaController
  protected lateinit var activePlayback: ActivePlayback
  protected val player =
    VoicePlayer(
      player = chapterMarkPlayer,
      mediaItemProvider = mediaItemProvider,
      repo = repository,
      positionUpdater = updater,
      seekTimeStore = SeekTimeStore(seekTimeStore),
      autoRewindAmountStore = AutoRewindAmountStore(autoRewindAmountStore),
      lastPlaybackSpeedStore = LastPlaybackSpeedStore(lastPlaybackSpeedStore),
      scope = scope + playerContext,
      volumeGain = VolumeGain(VolumeGainSetter()),
      sleepTimer = sleepTimer,
      chapterTimer = chapterTimer,
      analytics = analytics,
      historyRecorder = historyRecorder,
      commandSourceResolver = commandSourceResolver,
      listeningSessionRecorder = listeningSessionRecorder,
    )

  protected fun TestScope.delayConnection(
    app: PlayerControllerImpl,
  ): CompletableDeferred<MediaController> {
    val pending = CompletableDeferred<MediaController>()
    every { app.connection } returns MediaControllerConnection(backgroundScope) { pending }
    return pending
  }

  protected fun TestScope.runControllerCommands() {
    runCurrent()
    shadowOf(Looper.getMainLooper()).idle()
    runCurrent()
  }

  protected fun TestScope.finishBook() {
    val chapters = twoChaptersOfAMinute()
    setMediaItems(chapters, currentChapter = chapters.last(), positionInChapter = 59_000)
    player.prepare()
    awaitReady()
    TestPlayerRunHelper.play(internalPlayer).untilState(Player.STATE_ENDED)
    shadowOf(Looper.getMainLooper()).idle()
  }

  protected fun afterPositionWrite(book: Book, command: suspend () -> Unit) {
    var pending = true
    coEvery { repository.updateBook(book.id, any()) } coAnswers
      {
        currentBook = currentBook.update(secondArg<(BookContent) -> BookContent>())
        if (pending) {
          pending = false
          command()
        }
      }
  }

  protected fun beforePositionWrite(book: Book, command: suspend () -> Unit) {
    var pending = true
    coEvery { repository.updateBook(book.id, any()) } coAnswers
      {
        val update = secondArg<(BookContent) -> BookContent>()
        withContext(Dispatchers.Main) {
          if (pending) {
            pending = false
            command()
          }
          currentBook = currentBook.update(update)
        }
      }
  }

  protected suspend fun RemoteProgress.apply(position: RemotePosition) =
    position.book.id in apply(listOf(position))

  protected fun Book.remoteJump(time: Long = 20_000) =
    RemotePosition(
      this,
      ReadingProgress.InProgress(BookPosition(chapters.last().id, time)),
      Instant.fromEpochSeconds(123),
    )

  protected suspend fun TestScope.withPausedBook(
    playbackSpeed: Float = 1F,
    block: suspend (PlayerControllerImpl, Book) -> Unit,
  ) {
    setMediaItems(twoChaptersOfAMinute(), playbackSpeed = playbackSpeed)
    player.prepare()
    awaitReady()
    withAppController { block(it, currentBook) }
  }

  protected suspend fun withAppController(block: suspend (PlayerControllerImpl) -> Unit) {
    val context = ApplicationProvider.getApplicationContext<Application>()
    session = MediaSession.Builder(context, player).build()
    val connection = MediaController.Builder(context, session.token).buildAsync()
    try {
      shadowOf(Looper.getMainLooper()).idle()
      sessionController = connection.await()
      val app =
        spyk(
          PlayerControllerImpl(
            context = context,
            currentBookStoreId =
              CurrentBookStore(currentBookStore) {
                beforeSelection()
                repository.get(it)?.content?.isActive == true
              },
            lastPlaybackSpeedStore = LastPlaybackSpeedStore(lastPlaybackSpeedStore),
            chapterTimer = chapterTimer,
            bookRepository = repository,
            coordinator = coordinator,
            mediaItemProvider = mediaItemProvider,
            historyRecorder = historyRecorder,
          ),
        )
      every { app.connection } returns
        MediaControllerConnection(scope.backgroundScope) { CompletableDeferred(sessionController) }

      updater.attachTo(internalPlayer)
      activePlayback =
        ActivePlayback(app, player, updater, mediaItemProvider, historyRecorder, coordinator)
      activePlayback.attach()
      Dispatchers.setMain(StandardTestDispatcher(scope.testScheduler))
      block(app)
    } finally {
      Dispatchers.resetMain()
      MediaController.releaseFuture(connection)
      session.release()
    }
  }

  protected fun oneChapter(): List<Chapter> =
    listOf(chapter(ChapterMark(startMs = 0, endMs = 20_000, name = null)))

  protected fun startOfTheBook(): PlaybackPosition =
    PlaybackPosition(currentBook.id, currentBook.content.currentChapter, 0)

  protected fun playFromOutside(source: ListeningEvent.Source) {
    every { commandSourceResolver.current() } returns CommandSource(source)
    player.play()
  }

  protected fun TestScope.setMediaItems(
    chapters: List<Chapter>,
    currentChapter: Chapter = chapters.first(),
    positionInChapter: Long = 0,
    playbackSpeed: Float = 1F,
    lastPlayedAt: Instant = Instant.fromEpochMilliseconds(0),
    gain: Float = 0F,
    skipSilence: Boolean = false,
    bookId: BookId = this@VoicePlayerFixture.bookId,
  ) {
    currentBook =
      book(chapters, bookId).update {
        it.copy(
          currentChapter = currentChapter.id,
          positionInChapter = positionInChapter,
          status =
            if (currentChapter == chapters.first() && positionInChapter == 0L)
              BookCategory.NOT_STARTED
            else BookCategory.CURRENT,
          playbackSpeed = playbackSpeed,
          lastPlayedAt = lastPlayedAt,
          gain = gain,
          skipSilence = skipSilence,
        )
      }
    player.applySettings(currentBook.content)
    val items = mediaItemProvider.mediaItemsWithStartPosition(currentBook)
    player.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
    runCurrent()
  }

  protected fun chapter(vararg marks: ChapterMark): Chapter {
    return Chapter(
      id = ChapterId(Uuid.random().toString()),
      name = "chapter",
      duration = marks.maxOf { it.endMs },
      fileLastModified = Instant.fromEpochMilliseconds(0),
      markData =
        marks.map {
          MarkData(it.startMs, it.name ?: "mark ")
        },
      fileSize = 0,
    )
  }

  protected fun TestScope.awaitPreparedSkip() {
    awaitSkip()
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(internalPlayer)
    runControllerCommands()
  }

  protected fun TestScope.awaitSkip() {
    shadowOf(Looper.getMainLooper()).idle()
    runCurrent()
    awaitReady()
    shadowOf(Looper.getMainLooper()).idle()
    runCurrent()
    shadowOf(Looper.getMainLooper()).idle()
  }

  protected fun awaitReady() {
    TestPlayerRunHelper.runUntilPlaybackState(internalPlayer, Player.STATE_READY)
  }

  @IgnorableReturnValue
  protected fun Player.shouldHavePosition(
    currentMediaItemIndex: Int,
    currentPosition: Long,
  ): Player {
    scope.advanceUntilIdle()
    assertEquals(expected = currentMediaItemIndex, actual = this.currentMediaItemIndex)
    assertEquals(expected = currentPosition, actual = this.currentPosition)
    return this
  }

  protected fun twelveChapters(): Chapter {
    return chapter(
      *Array(11) { ChapterMark(startMs = it * 1_000L, endMs = it * 1_000L + 999, name = null) },
      ChapterMark(startMs = 11_000, endMs = 31_000, name = null),
    )
  }

  protected fun twoChaptersOfAMinute(): List<Chapter> {
    return List(2) { chapter(ChapterMark(startMs = 0, endMs = 60_000, name = null)) }
  }

  protected fun Player.next() {
    val (index, positionMs) = nextChapterTarget() ?: return
    seekTo(index, positionMs)
  }
}
