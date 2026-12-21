package voice.core.playback.session

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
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
import java.util.concurrent.ExecutionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.runner.RunWith
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.MarkData
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LockScreenSliderStore
import voice.core.playback.MemoryDataStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.session.search.BookSearchParser
import voice.core.playback.session.search.book
import voice.core.search.BookSearch
import voice.core.search.BookSearchResult

@RunWith(AndroidJUnit4::class)
class LibrarySessionCallbackTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val player = TestExoPlayerBuilder(context).build()
  private val session = MediaSession.Builder(context, player).build()
  private val scope = TestScope()
  private val lockScreenSliderStore = MemoryDataStore(true)
  private val lastPlaybackSpeedStore = MemoryDataStore(1F)
  private val currentBookStore = MemoryDataStore<BookId?>(null)
  private val books = mutableMapOf<BookId, Book>()
  private val bookRepository =
    mockk<BookRepository> {
      coEvery { this@mockk.get(any()) } answers { books[firstArg()] }
      coEvery { updateBook(any(), any()) } answers
        {
          val id = firstArg<BookId>()
          books[id] = books.getValue(id).update(secondArg<(BookContent) -> BookContent>())
        }
    }
  private val voicePlayer = mockk<VoicePlayer>(relaxed = true)
  private val positionUpdater = mockk<PositionUpdater>(relaxUnitFun = true)
  private val coordinator = PlaybackCoordinator(PlayStateManager())
  private val app = controller(context.packageName, context.applicationInfo.uid)
  private val notificationSession =
    mockk<MediaSession>(relaxed = true) {
      every { isMediaNotificationController(any()) } returns true
    }
  private val notification = controller(context.packageName, context.applicationInfo.uid)
  private val mediaItemProvider = mockk<MediaItemProvider>()
  private val bookSearch = mockk<BookSearch>()
  private val callback = callback(scope.backgroundScope)
  private val customCommand = SessionCommand(CustomCommand.CUSTOM_COMMAND_ACTION, Bundle.EMPTY)

  @After
  fun tearDown() {
    session.release()
    player.release()
    unmockkAll()
  }

  @Test
  fun `the app's own controllers can send custom commands`() {
    val result =
      callback.onConnect(session, controller(context.packageName, context.applicationInfo.uid))

    assertTrue(result.availableSessionCommands.contains(customCommand))
  }

  @Test
  fun `other apps can't send custom commands`() {
    val result = callback.onConnect(session, controller(OTHER_PACKAGE, OTHER_UID))

    assertTrue(result.isAccepted)
    assertFalse(result.availableSessionCommands.contains(customCommand))
  }

  @Test
  fun `a loaded book at the start follows the new first file`() = scope.runTest {
    val id = BookId("abs://item/book")
    val old = book(addBook().chapters + addBook().chapters, id)
    val reordered = book(old.chapters.reversed(), id)
    books[id] = reordered
    val updated = MediaItemsWithStartPosition(playbackItems(reordered), 0, 0)
    every { voicePlayer.currentMediaItem } returns playbackItems(old).first()
    every { voicePlayer.currentMediaItemIndex } returns 0
    every { voicePlayer.currentPosition } returns 0L
    every { voicePlayer.playbackParameters } returns PlaybackParameters.DEFAULT
    every { voicePlayer.playerError } returns null
    every { mediaItemProvider.mediaItemsWithStartPosition(reordered) } returns updated

    val _ = callback.onCustomCommand(session, app, customCommand, refreshArgs(id)).get()
    runCurrent()

    verify { voicePlayer.refreshSeries(updated) }
  }

  @Test
  fun `refreshed server chapters keep the live playback position`() = scope.runTest {
    val id = BookId("abs://item/book")
    val book = book(addBook().chapters, id)
    books[id] = book
    val marks = playbackItems(book)
    val updated = MediaItemsWithStartPosition(marks, 1, 500)
    every { voicePlayer.currentMediaItem } returns marks.last()
    every { voicePlayer.currentPosition } returns 500L
    every { voicePlayer.playbackParameters } returns PlaybackParameters.DEFAULT
    every { voicePlayer.playerError } returns null
    every {
      mediaItemProvider.mediaItemsWithStartPosition(
        book.update { it.copy(positionInChapter = 10_500) },
      )
    } returns updated
    val args = refreshArgs(id)

    val _ = callback.onCustomCommand(session, app, customCommand, args).get()
    runCurrent()

    verify { voicePlayer.refreshSeries(updated) }

    every { voicePlayer.mediaItemCount } returns marks.size
    every { voicePlayer.getMediaItemAt(any()) } answers { marks[firstArg<Int>()] }
    val _ = callback.onCustomCommand(session, app, customCommand, args).get()
    runCurrent()

    verify(exactly = 1) { voicePlayer.refreshSeries(updated) }
  }

  @Test
  fun `a malformed custom command is rejected`() {
    val args =
      Bundle().apply {
        putString(CustomCommand.CUSTOM_COMMAND_EXTRA, "{")
      }

    val result =
      callback.onCustomCommand(
        session,
        controller(context.packageName, context.applicationInfo.uid),
        customCommand,
        args,
      )

    assertEquals(SessionError.ERROR_NOT_SUPPORTED, result.get().resultCode)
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
    every { mediaItemProvider.recent() } returns null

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
    val book = mockk<Book>()
    val item =
      MediaItem(
        title = "The Hobbit",
        mediaId = MediaId.Book(BookId("book")),
        isPlayable = true,
        browsable = false,
        mediaType = MediaType.AudioBook,
      )
    every { mediaItemProvider.mediaItem(book) } returns item
    coEvery { bookSearch.search("tolkien") } returns
      listOf(BookSearchResult(book, emptyMap(), emptyMap(), score = 1))
    val librarySession = mockk<MediaLibrarySession>(relaxed = true)
    val androidAuto = controller(ANDROID_AUTO_PACKAGE, OTHER_UID)

    val _ = callback.onSearch(librarySession, androidAuto, "tolkien", null)
    val result =
      callback.onGetSearchResult(librarySession, androidAuto, "tolkien", 0, Int.MAX_VALUE, null)
    runCurrent()

    verify { librarySession.notifySearchResultChanged(androidAuto, "tolkien", 1, null) }
    assertEquals(expected = listOf(item), actual = result.get().value?.toList())
  }

  @Test
  fun `a failing library lookup is reported`() {
    mockkObject(Logger)
    coEvery { mediaItemProvider.item("book") } throws IllegalStateException()

    val result =
      callback(serviceLikeScope())
        .onGetItem(mockk(), controller(ANDROID_AUTO_PACKAGE, OTHER_UID), "book")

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
  fun `the app can reload the same book at its live position`() = scope.runTest {
    val book = addBook()
    val marks = playbackItems(book)
    every { mediaItemProvider.mediaItemsWithStartPosition(book) } returns
      MediaItemsWithStartPosition(marks, 0, 0)
    every { voicePlayer.currentMediaItem } returns marks.last()
    every { voicePlayer.playbackState } returns Player.STATE_IDLE
    every { voicePlayer.currentPosition } returns 500L

    val result = callback.onSetMediaItems(session, app, marks.toMutableList(), 1, 500)
    runCurrent()

    val items = result.get()
    assertEquals(expected = marks, actual = items.mediaItems)
    assertEquals(expected = 1, actual = items.startIndex)
    assertEquals(expected = 500, actual = items.startPositionMs)
    verify { voicePlayer.applySettings(book.content) }
  }

  @Test
  fun `a delayed resume keeps the prologue added after the reset`() = scope.runTest {
    val book = addBook()
    val marks = playbackItems(book)
    val prologue = marks.first().buildUpon().setMediaId("prologue").build()
    val updated = listOf(prologue) + marks
    every { mediaItemProvider.mediaItemsWithStartPosition(book) } returns
      MediaItemsWithStartPosition(updated, 1, 0)
    every { voicePlayer.currentMediaItem } returns marks.first()
    every { voicePlayer.currentPosition } returns 0L

    val result = callback.onSetMediaItems(session, app, marks.toMutableList(), 0, 0)
    runCurrent()

    assertEquals(updated, result.get().mediaItems)
    assertEquals(1, result.get().startIndex)
    assertEquals(0L, result.get().startPositionMs)
  }

  @Test
  fun `a delayed resume falls back to the saved start if the mark disappeared`() = scope.runTest {
    val book = addBook()
    val marks = playbackItems(book)
    val saved = MediaItemsWithStartPosition(marks.take(1), 0, 0)
    every { mediaItemProvider.mediaItemsWithStartPosition(book) } returns saved
    every { voicePlayer.currentMediaItem } returns marks.last()
    every { voicePlayer.currentPosition } returns 500L

    val result = callback.onSetMediaItems(session, app, marks.toMutableList(), 1, 500)
    runCurrent()

    assertEquals(saved, result.get())
  }

  @Test
  fun `the app can restart a finished book at zero`() = scope.runTest {
    val book = addBook { it.copy(positionInChapter = 20_000) }
    val marks = playbackItems(book)
    every { mediaItemProvider.mediaItemsWithStartPosition(book) } returns
      MediaItemsWithStartPosition(marks, 1, 10_000)
    every { voicePlayer.currentMediaItem } returns marks.last()
    every { voicePlayer.playbackState } returns Player.STATE_ENDED
    every { voicePlayer.nextMediaItemIndex } returns C.INDEX_UNSET

    val result = callback.onSetMediaItems(session, app, marks.toMutableList(), 0, 0)
    runCurrent()

    assertEquals(0, result.get().startIndex)
    assertEquals(0L, result.get().startPositionMs)
  }

  @Test
  fun `a delayed app load uses the saved start after a reset`() = scope.runTest {
    val book = addBook()
    val marks = playbackItems(book)
    every { mediaItemProvider.mediaItemsWithStartPosition(book) } returns
      MediaItemsWithStartPosition(marks, 0, 0)

    every { voicePlayer.currentPosition } returns 0L
    for (loaded in listOf(null, marks.first(), marks.last())) {
      every { voicePlayer.currentMediaItem } returns loaded
      val result = callback.onSetMediaItems(session, app, marks.toMutableList(), 1, 500)
      runCurrent()

      assertEquals(0, result.get().startIndex)
      assertEquals(0L, result.get().startPositionMs)
    }
  }

  @Test
  fun `a book that was never played starts at the last speed and keeps it`() = scope.runTest {
    lastPlaybackSpeedStore.updateData { 1.5F }
    val book = addBook()

    setChapterMarksFromApp(book)

    verify { voicePlayer.applySettings(match { it.playbackSpeed == 1.5F }) }
    assertEquals(expected = 1.5F, actual = books.getValue(book.id).content.playbackSpeed)
  }

  @Test
  fun `a played book starts at its own speed`() = scope.runTest {
    lastPlaybackSpeedStore.updateData { 1.5F }
    val book = addBook {
      it.copy(playbackSpeed = 1.25F, lastPlayedAt = Instant.fromEpochSeconds(1))
    }

    setChapterMarksFromApp(book)

    verify { voicePlayer.applySettings(match { it.playbackSpeed == 1.25F }) }
    assertEquals(expected = 1.25F, actual = books.getValue(book.id).content.playbackSpeed)
  }

  @Test
  fun `a chapter mark from another app plays the whole book from that mark`() = scope.runTest {
    val book = addBook()
    val marks = playbackItems(book)
    val bookFromMark = MediaItemsWithStartPosition(marks, 1, 0)
    coEvery { mediaItemProvider.mediaItemsWithStartPosition(marks[1].mediaId) } returns bookFromMark

    val result =
      callback.onSetMediaItems(
        session,
        controller(OTHER_PACKAGE, OTHER_UID),
        mutableListOf(marks[1]),
        0,
        500,
      )
    runCurrent()

    assertSame(expected = bookFromMark, actual = result.get())
    verify { voicePlayer.applySettings(book.content) }
  }

  @Test
  fun `another app asks for a book while one plays, its position is saved first`() = scope.runTest {
    every { voicePlayer.playWhenReady } returns true
    setChapterMarksFromCar()

    coVerifyOrder {
      positionUpdater.flushPositionNow()
      val _ = mediaItemProvider.mediaItemsWithStartPosition(any<String>())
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
    currentBookStore.updateData { book.id }
    val updated = book.update { it.copy(positionInChapter = 3_000) }
    every { mediaItemProvider.mediaItemsWithStartPosition(updated) } returns
      MediaItemsWithStartPosition(playbackItems(updated), 0, 3_000)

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
    currentBookStore.updateData { book.id }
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
    val marks = playbackItems(book)
    coEvery { mediaItemProvider.mediaItemsWithStartPosition(marks[1].mediaId) } coAnswers
      {
        coordinator.writeRemotePositions {
          assertTrue(coordinator.busy(book.id))
          assertFalse(coordinator.loadedOrBusy(other.content))
        }
        MediaItemsWithStartPosition(marks, 1, 0)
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
  fun `resuming playback applies the settings of the current book`() = scope.runTest {
    val book = addBook { it.copy(gain = 3F) }
    currentBookStore.updateData { book.id }
    every { mediaItemProvider.mediaItemsWithStartPosition(book) } returns
      MediaItemsWithStartPosition(playbackItems(book), 0, 0)

    val _ = callback.onPlaybackResumption(session, notification, true)
    runCurrent()

    verify { voicePlayer.applySettings(book.content) }
  }

  @Test
  fun `when Android Auto connects, the current book starts at its stored position`() =
    scope.runTest {
      val book = addBook { it.copy(gain = 3F) }
      currentBookStore.updateData { book.id }
      val items = MediaItemsWithStartPosition(playbackItems(book), 1, 3_000)
      every { mediaItemProvider.mediaItemsWithStartPosition(book) } returns items
      every { voicePlayer.playbackState } returns Player.STATE_IDLE

      val _ = callback.onConnect(session, controller(ANDROID_AUTO_PACKAGE, OTHER_UID))
      runCurrent()

      verifyOrder {
        voicePlayer.applySettings(book.content)
        voicePlayer.setMediaItems(items.mediaItems, 1, 3_000)
        voicePlayer.prepare()
      }
    }

  private fun TestScope.setChapterMarksFromCar() {
    val book = addBook()
    val marks = playbackItems(book)
    coEvery { mediaItemProvider.mediaItemsWithStartPosition(marks[0].mediaId) } returns
      MediaItemsWithStartPosition(marks, 0, 0)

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

  private fun refreshArgs(id: BookId) =
    Bundle().apply {
      putString(
        CustomCommand.CUSTOM_COMMAND_EXTRA,
        Json.encodeToString<CustomCommand>(CustomCommand.RefreshSeries(id)),
      )
    }

  private fun TestScope.setChapterMarksFromApp(book: Book) {
    val marks = playbackItems(book)
    every { mediaItemProvider.mediaItemsWithStartPosition(book) } returns
      MediaItemsWithStartPosition(marks, 0, 0)
    every { voicePlayer.currentMediaItem } returns marks.first()
    every { voicePlayer.currentPosition } returns 0L
    val result = callback.onSetMediaItems(session, app, marks.toMutableList(), 0, 0)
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

  private fun playbackItems(book: Book) =
    MediaItemProvider(
        mockk(),
        ApplicationProvider.getApplicationContext(),
        mockk { every { uri(any<String>()) } returns Uri.EMPTY },
        mockk(),
      )
      .playbackItems(book)

  // platform: Unlike TestScope.backgroundScope, it doesn't fail the test when a future fails.
  private fun serviceLikeScope() = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())

  private fun callback(coroutineScope: CoroutineScope) =
    LibrarySessionCallback(
      mediaItemProvider = mediaItemProvider,
      scope = coroutineScope,
      player = voicePlayer,
      bookSearchParser = BookSearchParser(),
      bookSearchHandler = mockk(),
      currentBookStoreId = CurrentBookStore(currentBookStore),
      bookRepository = bookRepository,
      commandSourceResolver = mockk(relaxed = true),
      context = context,
      lockScreenSliderStore = LockScreenSliderStore(lockScreenSliderStore),
      bookSearch = bookSearch,
      lastPlaybackSpeedStore = LastPlaybackSpeedStore(lastPlaybackSpeedStore),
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
