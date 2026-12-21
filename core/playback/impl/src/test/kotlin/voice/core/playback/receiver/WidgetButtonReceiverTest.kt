package voice.core.playback.receiver

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import voice.core.common.rootGraph
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.playback.MediaControllerConnection
import voice.core.playback.MemoryDataStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.session.MediaId
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.encode
import voice.core.playback.session.search.book

@RunWith(AndroidJUnit4::class)
class WidgetButtonReceiverTest {

  private val context = ApplicationProvider.getApplicationContext<Application>()
  private val intents = WidgetButtonIntentsImpl(context)
  private val book =
    book(
      chapters =
        listOf(
          Chapter(
            id = ChapterId("chapter"),
            name = "Chapter",
            duration = 10_000,
            fileLastModified = Instant.fromEpochMilliseconds(0),
            markData = emptyList(),
            fileSize = 0,
          ),
        ),
    )
  private val selection = CurrentBookStore(MemoryDataStore(book.id))
  private val history = mockk<ListeningHistoryRecorder>(relaxUnitFun = true)
  private val coordinator = PlaybackCoordinator(PlayStateManager())
  private val controller =
    mockk<MediaController>(relaxUnitFun = true) {
      every { isConnected } returns true
      every { currentMediaItem } returns item(book.id)
      every { currentMediaItemIndex } returns 0
      every { currentPosition } returns 1_000L
      every { duration } returns 10_000L
      every { playbackState } returns Player.STATE_READY
      every { playerError } returns null
      every { nextMediaItemIndex } returns C.INDEX_UNSET
      every { playWhenReady } returns false
      every { isCommandAvailable(any()) } returns true
    }
  private var pending = CompletableDeferred(controller)
  private val bookRepository =
    mockk<BookRepository> {
      coEvery { get(book.id) } returns book
    }
  private val items = listOf(item(book.id))
  private val provider =
    mockk<MediaItemProvider> {
      every { mediaItemsWithStartPosition(book) } returns MediaItemsWithStartPosition(items, 0, 0)
    }
  private val player =
    spyk(
      PlayerControllerImpl(
        context,
        selection,
        bookRepository,
        provider,
        history,
        coordinator,
        mockk(),
      ),
    ) {
      every { connection } returns MediaControllerConnection(MainScope()) { pending }
    }

  private fun item(id: BookId): MediaItem =
    MediaItem.Builder().setMediaId(MediaId.Chapter(id, book.chapters.first().id).encode()).build()

  @BeforeTest
  fun setUp() {
    rootGraph =
      object : WidgetButtonReceiver.Graph {
        override fun inject(target: WidgetButtonReceiver) {
          target.player = player
          target.bookRepository = bookRepository
          target.currentBookStore = selection
        }
      }
  }

  @Test
  fun `a widget for a removed book does not connect`() {
    coEvery { bookRepository.get(book.id) } returns null
    send(intents.playBook(book.id))
    verify(exactly = 0) {
      val _ = player.connection
    }
  }

  @Test
  fun `play and start over do not connect for an inactive book`() {
    coEvery { bookRepository.get(book.id) } returns
      book.copy(content = book.content.copy(isActive = false))
    send(intents.playBook(book.id))
    send(intents.startOver())
    verify(exactly = 0) {
      val _ = player.connection
    }
  }

  @Test
  fun `start over without a current book does not connect`() = runTest {
    selection.updateData { null }
    send(intents.startOver())
    verify(exactly = 0) {
      val _ = player.connection
    }
  }

  @Test
  fun `a delayed start over cannot cancel a later switch`() {
    val read = CompletableDeferred<Unit>()
    coEvery { bookRepository.get(book.id) } coAnswers
      {
        read.await()
        book
      }
    val other = book(book.chapters, BookId("other"))
    coEvery { bookRepository.get(other.id) } returns other
    val target = listOf(item(other.id))
    every { provider.mediaItemsWithStartPosition(other) } returns
      MediaItemsWithStartPosition(target, 0, 0)
    pending = CompletableDeferred()

    send(intents.startOver())
    assertTrue(coordinator.hasPositionChange(book.id))
    send(intents.playBook(other.id))
    read.complete(Unit)
    shadowOf(Looper.getMainLooper()).idle()
    pending.complete(controller)
    shadowOf(Looper.getMainLooper()).idle()

    verifyOrder {
      controller.setMediaItems(target, 0, 0)
      controller.play()
    }
    verify(exactly = 0) { controller.seekTo(any(), any()) }
  }

  @Test
  fun `widget commands stay with the book selected before the connection`() = runTest {
    pending = CompletableDeferred()
    send(intents.startOver())
    send(intents.playPause())
    send(intents.fastForward())
    send(intents.rewind())
    send(automation("Play"))
    send(intents.playBook(book.id))
    val other = BookId("other")
    assertTrue(coordinator.hasPositionChange(book.id))
    assertFalse(coordinator.hasPositionChange(other))
    selection.updateData { other }
    every { controller.currentMediaItem } returns item(other)
    pending.complete(controller)
    shadowOf(Looper.getMainLooper()).idle()
    assertFalse(coordinator.hasPositionChange(book.id))
    verify(exactly = 0) {
      controller.seekTo(any(), any())
      controller.seekForward()
      controller.seekBack()
      controller.play()
      controller.pause()
    }
  }

  @Test
  fun `start over is recorded as coming from the widget`() {
    send(intents.startOver())

    verifyOrder {
      history.record(ListeningEvent.Type.Seek, ListeningEvent.Source.Widget, any(), any())
      controller.seekTo(0, 0)
      controller.play()
    }
  }

  @Test
  fun `the book paused for another one is recorded as paused from the widget`() = runTest {
    val other = BookId("other")
    selection.updateData { other }
    every { controller.currentMediaItem } returns item(other)
    every { controller.playWhenReady } returns true

    send(intents.playBook(book.id))

    verifyOrder {
      history.record(
        ListeningEvent.Type.Pause,
        ListeningEvent.Source.Widget,
        match { it.bookId == other },
        null,
      )
      controller.pause()
      controller.setMediaItems(items, 0, 0)
      controller.play()
    }
  }

  @Test
  fun `a widget for another book leaves the paused book alone`() = runTest {
    val other = BookId("other")
    selection.updateData { other }
    every { controller.currentMediaItem } returns item(other)
    pending = CompletableDeferred()

    send(intents.playBook(book.id))
    assertTrue(coordinator.hasPositionChange(book.id))
    assertFalse(coordinator.hasPositionChange(other))
    pending.complete(controller)
    shadowOf(Looper.getMainLooper()).idle()

    verify(exactly = 0) { controller.pause() }
    verifyOrder {
      controller.setMediaItems(items, 0, 0)
      controller.play()
    }
  }

  @Test
  fun `fast forward on the widget skips from the widget and sends no play`() {
    send(intents.fastForward())

    verify {
      history.record(ListeningEvent.Type.SkipForward, ListeningEvent.Source.Widget, any(), null)
      controller.seekForward()
    }
    verify(exactly = 0) {
      controller.play()
      controller.pause()
    }
  }

  @Test
  fun `rewind on the widget skips back from the widget and sends no play`() {
    send(intents.rewind())

    verify {
      history.record(ListeningEvent.Type.SkipBack, ListeningEvent.Source.Widget, any(), null)
      controller.seekBack()
    }
    verify(exactly = 0) {
      controller.play()
      controller.pause()
    }
  }

  @Test
  fun `automation rewind skips back from the widget and sends no play`() {
    send(automation("Rewind"))

    verify {
      history.record(ListeningEvent.Type.SkipBack, ListeningEvent.Source.Widget, any(), null)
      controller.seekBack()
    }
    verify(exactly = 0) {
      controller.play()
      controller.pause()
    }
  }

  @Test
  fun `automation rewind, then play, plays from the widget after the skip back`() {
    send(automation("Rewind"))
    send(automation("Play"))

    verifyOrder {
      controller.seekBack()
      controller.play()
    }
  }

  @Test
  fun `automation play is a play from the widget`() {
    send(automation("Play"))

    verify {
      history.record(ListeningEvent.Type.Play, ListeningEvent.Source.Widget, any(), null)
      controller.play()
    }
    verify(exactly = 0) { controller.pause() }
  }

  private fun automation(action: String): Intent {
    return Intent("voice.WidgetAction")
      .setComponent(ComponentName(context, WidgetButtonReceiver::class.java))
      .putExtra("action", action)
  }

  private fun send(intent: Intent) {
    context.sendBroadcast(intent)
    shadowOf(Looper.getMainLooper()).idle()
  }
}
