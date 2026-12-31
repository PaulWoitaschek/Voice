package voice.core.playback.session

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.SessionError
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import java.time.Duration
import java.util.concurrent.ExecutionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.MarkData
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.LockScreenSliderStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.session.search.BookSearchHandler
import voice.core.playback.session.search.BookSearchParser
import voice.core.playback.session.search.book
import voice.core.search.BookSearch
import voice.core.search.BookSearchResult
import voice.core.store.Store

@RunWith(AndroidJUnit4::class)
class LibrarySessionCallbackTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val player = TestExoPlayerBuilder(context).build()
  private val session = MediaSession.Builder(context, player).build()
  private val scope = TestScope()
  private val lockScreenSliderStore = Store(true)
  private val currentBookStore =
    CurrentBookStore(Store<BookId?>(null)) { books[it]?.content?.isActive == true }
  private val books = mutableMapOf<BookId, Book>()
  private val bookRepository =
    mockk<BookRepository> {
      coEvery { this@mockk.get(any()) } answers { books[firstArg()] }
      coEvery { all() } answers { books.values.toList() }
    }
  private val voicePlayer = mockk<VoicePlayer>(relaxed = true)
  private val positionUpdater = mockk<PositionUpdater>(relaxUnitFun = true)
  private val coordinator =
    PlaybackCoordinator(PlayStateManager(), mockk(relaxUnitFun = true)).apply {
      session = mockk<ActivePlayback> { every { this@mockk.player } returns voicePlayer }
    }
  private val notificationSession =
    mockk<MediaSession>(relaxed = true) {
      every { isMediaNotificationController(any()) } returns true
    }
  private val notification = controller(context.packageName, context.applicationInfo.uid)
  private val mediaItemProvider =
    MediaItemProvider(
      bookRepository,
      ApplicationProvider.getApplicationContext(),
      mockk(),
      currentBookStore,
    )
  private val bookSearch = mockk<BookSearch>()
  private val callback = callback(scope.backgroundScope)

  @After
  fun tearDown() {
    session.release()
    player.release()
    unmockkAll()
  }

  @Test
  fun `a headset press while paused keeps the CPU awake through the double tap delay`() {
    shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
    every { voicePlayer.playWhenReady } returns false

    for (key in listOf(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
      sendMediaButton(KeyEvent(KeyEvent.ACTION_DOWN, key))
      val lock = assertNotNull(ShadowPowerManager.getLatestWakeLock())
      ShadowSystemClock.advanceBy(
        Duration.ofMillis(ViewConfiguration.getDoubleTapTimeout().toLong()),
      )
      assertTrue(lock.isHeld)
      ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
      assertFalse(lock.isHeld)
    }
  }

  @Test
  fun `a headset press with the screen on needs no wake lock`() {
    every { voicePlayer.playWhenReady } returns false
    sendMediaButton(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK))

    assertNull(ShadowPowerManager.getLatestWakeLock())
  }

  @Test
  fun `other buttons, releases, repeats and presses during playback need no wake lock`() {
    shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
    every { voicePlayer.playWhenReady } returns false
    sendMediaButton(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
    sendMediaButton(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HEADSETHOOK))
    sendMediaButton(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK, 1))
    every { voicePlayer.playWhenReady } returns true
    sendMediaButton(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK))

    assertNull(ShadowPowerManager.getLatestWakeLock())
  }

  private fun sendMediaButton(event: KeyEvent) {
    val intent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, event)
    assertFalse(callback.onMediaButtonEvent(session, notification, intent))
  }

  @Test
  fun `other apps get only the standard session and library commands`() {
    val result = callback.onConnect(session, controller(OTHER_PACKAGE, OTHER_UID))

    assertTrue(result.isAccepted)
    assertEquals(
      ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS,
      result.availableSessionCommands,
    )
  }

  @Test
  fun `turning the lock screen slider off stops seeking from the notification`() = scope.runTest {
    lockScreenSliderStore.updateData { false }

    callback.onPostConnect(notificationSession, notification)
    runCurrent()

    val commands = notificationCommands().last()
    assertFalse(commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    assertTrue(commands.contains(Player.COMMAND_SEEK_BACK))
    assertTrue(commands.contains(Player.COMMAND_SEEK_FORWARD))
  }

  @Test
  fun `turning the lock screen slider back on lets the notification seek again`() = scope.runTest {
    lockScreenSliderStore.updateData { false }
    callback.onPostConnect(notificationSession, notification)
    runCurrent()

    lockScreenSliderStore.updateData { true }
    runCurrent()

    assertTrue(notificationCommands().last().contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
  }

  @Test
  fun `the app's own player can still seek with the lock screen slider off`() = scope.runTest {
    lockScreenSliderStore.updateData { false }

    val result =
      callback.onConnect(session, controller(context.packageName, context.applicationInfo.uid))

    assertTrue(result.availablePlayerCommands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
  }

  @Test
  fun `without a book to resume, Android offers no recent book`() {
    val result =
      callback.onGetLibraryRoot(
        mockk(),
        controller(OTHER_PACKAGE, OTHER_UID),
        LibraryParams.Builder().setRecent(true).build(),
      )

    assertEquals(SessionError.ERROR_NOT_SUPPORTED, result.get().resultCode)
  }

  @Test
  fun `searching in Android Auto lists the matching books`() = scope.runTest {
    val book = addBook()
    coEvery { bookSearch.search("tolkien") } returns
      listOf(BookSearchResult(book, emptyMap(), emptyMap(), score = 1))
    val librarySession = mockk<MediaLibrarySession>(relaxed = true)
    val androidAuto = controller(ANDROID_AUTO_PACKAGE, OTHER_UID)

    val _ = callback.onSearch(librarySession, androidAuto, "tolkien", null)
    val result =
      callback.onGetSearchResult(librarySession, androidAuto, "tolkien", 0, Int.MAX_VALUE, null)
    runCurrent()

    verify { librarySession.notifySearchResultChanged(androidAuto, "tolkien", 1, null) }
    assertEquals(MediaId.Book(book.id), result.get().value?.single()?.mediaId?.toMediaIdOrNull())
  }

  @Test
  fun `a failing library lookup is reported`() {
    mockkObject(Logger)
    val book = addBook()
    coEvery { bookRepository.get(book.id) } throws IllegalStateException()

    val result =
      callback(serviceLikeScope())
        .onGetItem(
          mockk(),
          controller(ANDROID_AUTO_PACKAGE, OTHER_UID),
          MediaId.Book(book.id).encode(),
        )

    assertFailsWith<ExecutionException> { result.get() }
    verify { Logger.nonFatal(ofType<IllegalStateException>()) }
  }

  @Test
  fun `without a current book, there is nothing to resume`() {
    mockkObject(Logger)

    val result = callback(serviceLikeScope()).onPlaybackResumption(session, notification, true)

    val exception = assertFailsWith<ExecutionException> { result.get() }
    assertIs<UnsupportedOperationException>(exception.cause)
    verify(exactly = 0) { Logger.nonFatal(any()) }
  }

  @Test
  fun `a car request cannot select a server book hidden while saving the speed`() = scope.runTest {
    val selected = addBook()
    val book = book(selected.chapters, BookId("abs://item/example"))
    books[book.id] = book
    currentBookStore.selectPlaying(selected.id)
    coEvery { voicePlayer.saveDefaultSpeed(book) } answers { books.remove(book.id) }

    val result =
      callback(serviceLikeScope())
        .onSetMediaItems(
          session,
          controller(ANDROID_AUTO_PACKAGE, OTHER_UID),
          mutableListOf(MediaItem.Builder().setMediaId(MediaId.Book(book.id).encode()).build()),
          0,
          0,
        )
    assertIs<UnsupportedOperationException>(
      assertFailsWith<ExecutionException> { result.get() }.cause,
    )
    assertEquals(selected.id, currentBookStore.data.first())
    verify(exactly = 0) { voicePlayer.applySettings(any()) }
  }

  @Test
  fun `a reset during resumption starts the book at its new position`() = scope.runTest {
    val book = addBook { it.copy(status = BookCategory.CURRENT, positionInChapter = 12_000) }
    currentBookStore.selectPlaying(book.id)
    coEvery { voicePlayer.saveDefaultSpeed(book) } answers
      {
        books[book.id] = book.update { it.copy(positionInChapter = 0) }
      }

    val result = callback.onPlaybackResumption(session, notification, true)
    runCurrent()
    assertEquals(0, result.get().startIndex)
    assertEquals(0L, result.get().startPositionMs)
  }

  @Test
  fun `resumption restarts only a finished book`() = scope.runTest {
    val book = addBook { it.copy(positionInChapter = 13_000, status = BookCategory.FINISHED) }
    currentBookStore.selectPlaying(book.id)
    val complete = callback.onPlaybackResumption(session, notification, true)
    runCurrent()
    assertEquals(0, complete.get().startIndex)
    assertEquals(0L, complete.get().startPositionMs)
    books[book.id] = book.update { it.copy(status = BookCategory.CURRENT) }
    val near = callback.onPlaybackResumption(session, notification, true)
    runCurrent()
    assertEquals(1, near.get().startIndex)
    assertEquals(3_000L, near.get().startPositionMs)
  }

  @Test
  fun `a voice search starts the matching book at its saved position`() = scope.runTest {
    val selected = addBook()
    currentBookStore.selectPlaying(selected.id)
    val book = addBook { it.copy(status = BookCategory.CURRENT, positionInChapter = 12_000) }
    val request =
      MediaItem.Builder()
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(book.name).build())
        .build()

    val result =
      callback.onSetMediaItems(
        session,
        controller(ANDROID_AUTO_PACKAGE, OTHER_UID),
        mutableListOf(request),
        0,
        0,
      )
    runCurrent()

    assertEquals(book.id, currentBookStore.data.first())
    assertEquals(1, result.get().startIndex)
    assertEquals(2_000, result.get().startPositionMs)
  }

  @Test
  fun `a chapter mark from the car opens a finished book at that mark`() = scope.runTest {
    val book = addBook { it.copy(status = BookCategory.FINISHED) }
    val marks = mediaItemProvider.playbackItems(book)
    val settings = book.content.copy(playbackSpeed = 1.5F)
    coEvery { voicePlayer.saveDefaultSpeed(book) } answers
      {
        books[book.id] = book.copy(content = settings)
      }

    val result =
      callback.onSetMediaItems(
        session,
        controller(ANDROID_AUTO_PACKAGE, OTHER_UID),
        mutableListOf(marks[1]),
        0,
        500,
      )
    runCurrent()

    val items = result.get()
    assertEquals(marks.map { it.mediaId }, items.mediaItems.map { it.mediaId })
    assertEquals(1, items.startIndex)
    assertEquals(0, items.startPositionMs)
    assertEquals(book.id, currentBookStore.data.first())
    coVerify(exactly = 1) { voicePlayer.saveDefaultSpeed(book) }
    verify { voicePlayer.applySettings(settings.copy(status = BookCategory.CURRENT)) }
  }

  @Test
  fun `a delayed request from the car keeps a newer selection`() = scope.runTest {
    val book = addBook()
    val newer = addBook()
    val read = CompletableDeferred<Book>()
    coEvery { bookRepository.get(book.id) } coAnswers { read.await() }

    val result =
      callback(serviceLikeScope())
        .onSetMediaItems(
          session,
          controller(ANDROID_AUTO_PACKAGE, OTHER_UID),
          mutableListOf(mediaItemProvider.mediaItem(book)),
          0,
          0,
        )
    assertFalse(result.isDone)
    currentBookStore.selectPlaying(newer.id)
    assertTrue(read.complete(book))

    assertTrue(result.isDone)
    assertIs<UnsupportedOperationException>(
      assertFailsWith<ExecutionException> { result.get() }.cause,
    )
    assertEquals(newer.id, currentBookStore.data.first())
    verify(exactly = 0) { voicePlayer.applySettings(any()) }
    assertFalse(coordinator.loadedOrBusy(book.content))
  }

  @Test
  fun `resumption stops if the selection changes while preparing the settings`() = scope.runTest {
    val book = addBook()
    val other = addBook()
    currentBookStore.selectPlaying(book.id)
    coEvery { voicePlayer.saveDefaultSpeed(book) } coAnswers
      {
        currentBookStore.selectPlaying(other.id)
      }

    val result = callback(serviceLikeScope()).onPlaybackResumption(session, notification, true)

    assertIs<UnsupportedOperationException>(
      assertFailsWith<ExecutionException> { result.get() }.cause,
    )
    assertEquals(other.id, currentBookStore.data.first())
    verify(exactly = 0) { voicePlayer.applySettings(any()) }
    assertFalse(coordinator.loadedOrBusy(book.content))
  }

  @Test
  fun `a disconnected service cannot finish preparing a book for Android Auto`() = scope.runTest {
    val book = addBook()
    currentBookStore.selectPlaying(book.id)
    every { voicePlayer.playbackState } returns Player.STATE_IDLE
    coEvery { voicePlayer.saveDefaultSpeed(book) } coAnswers
      {
        coordinator.session = null
      }

    val _ = callback.onConnect(session, controller(ANDROID_AUTO_PACKAGE, OTHER_UID))
    runCurrent()

    verify(exactly = 0) {
      voicePlayer.applySettings(any())
      voicePlayer.setMediaItems(any(), any(), any())
      voicePlayer.prepare()
    }
    assertFalse(coordinator.loadedOrBusy(book.content))
  }

  @Test
  fun `Android Auto keeps playback that started while it prepared the recent book`() =
    scope.runTest {
      val book = addBook()
      currentBookStore.selectPlaying(book.id)
      every { voicePlayer.playbackState } returns Player.STATE_IDLE
      val read = CompletableDeferred<Book>()
      coEvery { bookRepository.get(book.id) } coAnswers { read.await() }

      val _ = callback.onConnect(session, controller(ANDROID_AUTO_PACKAGE, OTHER_UID))
      runCurrent()
      assertTrue(coordinator.busy(book.id))
      every { voicePlayer.playbackState } returns Player.STATE_READY
      assertTrue(read.complete(book))
      runCurrent()

      verify(exactly = 0) {
        voicePlayer.applySettings(any())
        voicePlayer.setMediaItems(any(), any(), any())
        voicePlayer.prepare()
      }
      assertFalse(coordinator.loadedOrBusy(book.content))
    }

  @Test
  fun `another app asks for a book while one plays, its position is saved first`() = scope.runTest {
    every { voicePlayer.playWhenReady } returns true
    setChapterMarksFromCar()

    coVerifyOrder {
      positionUpdater.flushPositionNow()
      val _ = bookRepository.get(any())
    }
  }

  @Test
  fun `another app asks for a book while none plays, the stored position stays`() = scope.runTest {
    every { voicePlayer.playWhenReady } returns false
    setChapterMarksFromCar()

    coVerify(exactly = 0) { positionUpdater.flushPositionNow() }
  }

  @Test
  fun `resuming during an import reads the new position after the write`() = scope.runTest {
    val book = addBook()
    currentBookStore.selectPlaying(book.id)
    val updated = book.update { it.copy(status = BookCategory.CURRENT, positionInChapter = 3_000) }

    val result = coordinator.writeRemotePositions {
      val resume = callback.onPlaybackResumption(session, notification, true)
      runCurrent()
      coVerify(exactly = 0) {
        val _ = bookRepository.get(book.id)
      }
      books[book.id] = updated
      resume
    }
    runCurrent()

    assertTrue(result.isDone)
    assertEquals(3_000, result.get().startPositionMs)
  }

  @Test
  fun `cancelling a load lets a later import update the book`() = scope.runTest {
    val book = addBook()
    currentBookStore.selectPlaying(book.id)
    coEvery { bookRepository.get(book.id) } coAnswers { awaitCancellation() }

    val resume = callback.onPlaybackResumption(session, notification, true)
    runCurrent()
    assertTrue(coordinator.loadedOrBusy(book.content))

    assertTrue(resume.cancel(false))
    runCurrent()
    assertFalse(coordinator.loadedOrBusy(book.content))
  }

  @Test
  fun `a local start protects only its book before the player receives it`() = scope.runTest {
    val book = addBook()
    val other = addBook()
    val marks = mediaItemProvider.playbackItems(book)
    coEvery { bookRepository.get(book.id) } coAnswers
      {
        coordinator.writeRemotePositions {
          assertTrue(coordinator.busy(book.id))
          assertFalse(coordinator.loadedOrBusy(other.content))
        }
        book
      }

    val result =
      callback.onSetMediaItems(
        session,
        controller(OTHER_PACKAGE, OTHER_UID),
        mutableListOf(marks[1]),
        0,
        0,
      )
    runCurrent()

    assertTrue(result.isDone)
    assertEquals(1, result.get().startIndex)
    assertTrue(coordinator.loadedOrBusy(book.content))
    assertFalse(coordinator.busy(book.id))
    val replacement = other.content.copy(id = book.id)
    assertFalse(coordinator.loadedOrBusy(replacement))
    coordinator.onMediaItemChanged(null)
    assertFalse(coordinator.loadedOrBusy(book.content))
  }

  @Test
  fun `the resumption card shows the book without preparing the player`() = scope.runTest {
    val book = addBook()
    currentBookStore.selectPlaying(book.id)

    val result = callback.onPlaybackResumption(session, notification, false)
    runCurrent()

    assertEquals(MediaId.Book(book.id), result.get().mediaItems.single().mediaId.toMediaIdOrNull())
    coVerify(exactly = 0) {
      voicePlayer.saveDefaultSpeed(any())
    }
    assertFalse(coordinator.loadedOrBusy(book.content))
  }

  @Test
  fun `resuming playback applies the settings of the current book`() = scope.runTest {
    val book = addBook { it.copy(gain = 3F) }
    currentBookStore.selectPlaying(book.id)

    val _ = callback.onPlaybackResumption(session, notification, true)
    runCurrent()

    verify { voicePlayer.applySettings(book.content) }
  }

  @Test
  fun `when Android Auto connects, the current book starts at its stored position`() =
    scope.runTest {
      val book = addBook {
        it.copy(status = BookCategory.CURRENT, gain = 3F, positionInChapter = 13_000)
      }
      currentBookStore.selectPlaying(book.id)
      val marks = mediaItemProvider.playbackItems(book)
      every { voicePlayer.playbackState } returns Player.STATE_IDLE

      val _ = callback.onConnect(session, controller(ANDROID_AUTO_PACKAGE, OTHER_UID))
      runCurrent()

      verifyOrder {
        voicePlayer.applySettings(book.content)
        voicePlayer.setMediaItems(marks, 1, 3_000)
        voicePlayer.prepare()
      }
    }

  private fun TestScope.setChapterMarksFromCar() {
    val book = addBook()
    val marks = mediaItemProvider.playbackItems(book)

    val result =
      callback.onSetMediaItems(
        session,
        controller(ANDROID_AUTO_PACKAGE, OTHER_UID),
        mutableListOf(marks[0]),
        0,
        0,
      )
    runCurrent()
    val _ = result.get()
  }

  private fun addBook(update: (BookContent) -> BookContent = { it }): Book {
    val chapter =
      Chapter(
        id = ChapterId(Uuid.random().toString()),
        name = "file",
        duration = 20_000,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        markData = listOf(MarkData(0, "One"), MarkData(10_000, "Two")),
        fileSize = 0,
      )
    return book(listOf(chapter)).update(update).also { books[it.id] = it }
  }

  // platform: Unlike TestScope.backgroundScope, it doesn't fail the test when a future fails.
  private fun serviceLikeScope() = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())

  private fun callback(coroutineScope: CoroutineScope) =
    LibrarySessionCallback(
      mediaItemProvider = mediaItemProvider,
      scope = coroutineScope,
      player = voicePlayer,
      bookSearchParser = BookSearchParser(),
      bookSearchHandler = BookSearchHandler(bookRepository, currentBookStore),
      currentBookStoreId = currentBookStore,
      bookRepository = bookRepository,
      commandSourceResolver = mockk(relaxed = true),
      context = context,
      lockScreenSliderStore = LockScreenSliderStore(lockScreenSliderStore),
      bookSearch = bookSearch,
      positionUpdater = positionUpdater,
      coordinator = coordinator,
    )

  private fun notificationCommands(): List<Player.Commands> {
    val commands = mutableListOf<Player.Commands>()
    verify { notificationSession.setAvailableCommands(notification, any(), capture(commands)) }
    return commands
  }

  private fun controller(
    packageName: String,
    uid: Int,
  ) =
    MediaSession.ControllerInfo.createTestOnlyControllerInfo(
      packageName,
      0,
      uid,
      MEDIA3_CONTROLLER_VERSION,
      MEDIA3_CONTROLLER_VERSION,
      false,
      Bundle.EMPTY,
      true,
    )

  private companion object {
    const val OTHER_PACKAGE = "com.example.remote"
    const val ANDROID_AUTO_PACKAGE = "com.google.android.projection.gearhead"
    const val OTHER_UID = 10_123
    const val MEDIA3_CONTROLLER_VERSION = 1
  }
}
