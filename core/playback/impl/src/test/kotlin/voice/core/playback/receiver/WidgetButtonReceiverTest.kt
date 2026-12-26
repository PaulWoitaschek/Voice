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
import io.mockk.coVerify
import io.mockk.coVerifyOrder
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
import voice.core.playback.MemoryStore
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.session.ActivePlayback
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
  private val selection =
    MemoryStore<BookId?>(book.id).let { CurrentBookStore(it.data, it::updateData) { true } }
  private val history = mockk<ListeningHistoryRecorder>(relaxUnitFun = true)
  private val coordinator = PlaybackCoordinator(PlayStateManager(), history)
  private val controller = mockk<MediaController> { every { isConnected } returns true }
  private var pending = CompletableDeferred(controller)
  private var loaded: MediaItem? = item(book.id)
  private val player =
    mockk<VoicePlayer>(relaxUnitFun = true) {
      every { currentMediaItem } answers { loaded }
      every { setMediaItems(any(), any(), any()) } answers
        {
          loaded = firstArg<List<MediaItem>>()[secondArg<Int>()]
        }
      every { currentMediaItemIndex } returns 0
      every { currentPosition } returns 1_000L
      every { duration } returns 10_000L
      every { playbackState } returns Player.STATE_READY
      every { playerError } returns null
      every { nextMediaItemIndex } returns C.INDEX_UNSET
      every { playWhenReady } returns false
      every { isCommandAvailable(any()) } returns true
    }
  private val bookRepository =
    mockk<BookRepository> {
      coEvery { get(book.id) } returns book
    }
  private val items = listOf(item(book.id))
  private val provider =
    mockk<MediaItemProvider> {
      every { mediaItemsWithStartPosition(book) } returns MediaItemsWithStartPosition(items, 0, 0)
    }
  private val app =
    spyk(
      PlayerControllerImpl(
        context,
        selection,
        bookRepository,
        provider,
        history,
        coordinator,
        mockk(),
        mockk(),
      ),
    ) {
      every { connection } returns MediaControllerConnection(MainScope()) { pending }
    }

  private fun item(id: BookId): MediaItem =
    MediaItem.Builder().setMediaId(MediaId.Chapter(id, book.chapters.first().id).encode()).build()

  @BeforeTest
  fun setUp() {
    coordinator.session = ActivePlayback(app, player, mockk(), provider, history, coordinator)
    rootGraph =
      object : WidgetButtonReceiver.Graph {
        override fun inject(target: WidgetButtonReceiver) {
          target.player = app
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
      val _ = app.connection
    }
  }

  @Test
  fun `play and start over do not connect for an inactive book`() {
    coEvery { bookRepository.get(book.id) } returns
      book.copy(content = book.content.copy(isActive = false))
    send(intents.playBook(book.id))
    send(intents.startOver())
    verify(exactly = 0) {
      val _ = app.connection
    }
  }

  @Test
  fun `start over without a current book does not connect`() = runTest {
    selection.clearIf { true }
    send(intents.startOver())
    verify(exactly = 0) {
      val _ = app.connection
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
    assertTrue(coordinator.order.hasPositionChange(book.id))
    send(intents.playBook(other.id))
    assertFalse(coordinator.order.hasPositionChange(book.id))
    assertTrue(coordinator.order.hasPositionChange(other.id))
    read.complete(Unit)
    shadowOf(Looper.getMainLooper()).idle()
    pending.complete(controller)
    shadowOf(Looper.getMainLooper()).idle()

    verifyOrder {
      player.setMediaItems(target, 0, 0)
      player.playFrom(ListeningEvent.Source.Widget)
    }
    verify(exactly = 0) { player.seekTo(any(), any()) }
    verify(exactly = 1) { player.playFrom(any()) }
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
    assertTrue(coordinator.order.hasPositionChange(book.id))
    assertFalse(coordinator.order.hasPositionChange(other))
    selection.selectPlaying(other)
    loaded = item(other)
    pending.complete(controller)
    shadowOf(Looper.getMainLooper()).idle()
    assertFalse(coordinator.order.hasPositionChange(book.id))
    coVerify(exactly = 0) {
      player.setMediaItems(any(), any(), any())
      player.seekTo(any(), any())
      player.skipFrom(any(), any())
    }
    verifyNoPlaybackChange()
  }

  @Test
  fun `start over is recorded as coming from the widget`() {
    send(intents.startOver())

    verifyOrder {
      history.record(
        ListeningEvent.Type.Seek,
        ListeningEvent.Source.Widget,
        PlaybackPosition(book.id, book.chapters.first().id, 1_000),
        PlaybackPosition(book.id, book.chapters.first().id, 0),
      )
      player.seekTo(0, 0)
      player.playFrom(ListeningEvent.Source.Widget)
    }
  }

  @Test
  fun `play pause on the widget pauses the playing book`() {
    every { player.playWhenReady } returns true

    send(intents.playPause())

    verify { player.pauseFrom(ListeningEvent.Source.Widget) }
    verify(exactly = 0) { player.playFrom(any()) }
  }

  @Test
  fun `the widget pauses the playing book before loading another one`() = runTest {
    val other = BookId("other")
    selection.selectPlaying(other)
    loaded = item(other)
    every { player.playWhenReady } returns true

    send(intents.playBook(book.id))

    verifyOrder {
      player.pauseFrom(ListeningEvent.Source.Widget)
      player.applySettings(book.content)
      player.setMediaItems(items, 0, 0)
      player.prepare()
      player.playFrom(ListeningEvent.Source.Widget)
    }
  }

  @Test
  fun `a widget for another book leaves the paused book alone`() = runTest {
    val other = BookId("other")
    selection.selectPlaying(other)
    loaded = item(other)
    pending = CompletableDeferred()

    send(intents.playBook(book.id))
    assertTrue(coordinator.order.hasPositionChange(book.id))
    assertFalse(coordinator.order.hasPositionChange(other))
    pending.complete(controller)
    shadowOf(Looper.getMainLooper()).idle()

    verify(exactly = 0) {
      player.pause()
      player.pauseFrom(any())
    }
    verifyOrder {
      player.setMediaItems(items, 0, 0)
      player.playFrom(ListeningEvent.Source.Widget)
    }
  }

  @Test
  fun `fast forward on the widget skips from the widget and sends no play`() {
    send(intents.fastForward())

    coVerify { player.skipFrom(ListeningEvent.Type.SkipForward, ListeningEvent.Source.Widget) }
    verifyNoPlaybackChange()
  }

  @Test
  fun `fast forward on the widget loads the selected book without starting playback`() {
    loaded = null
    every { player.playbackState } returns Player.STATE_IDLE

    send(intents.fastForward())

    coVerifyOrder {
      player.setMediaItems(items, 0, 0)
      player.prepare()
      player.skipFrom(ListeningEvent.Type.SkipForward, ListeningEvent.Source.Widget)
    }
    verifyNoPlaybackChange()
  }

  @Test
  fun `rewind on the widget skips back from the widget and sends no play`() {
    send(intents.rewind())

    coVerify { player.skipFrom(ListeningEvent.Type.SkipBack, ListeningEvent.Source.Widget) }
    verifyNoPlaybackChange()
  }

  @Test
  fun `automation rewind skips back from the widget and sends no play`() {
    send(automation("Rewind"))

    coVerify { player.skipFrom(ListeningEvent.Type.SkipBack, ListeningEvent.Source.Widget) }
    verifyNoPlaybackChange()
  }

  @Test
  fun `automation rewind, then play, plays from the widget after the skip back`() {
    val skip = CompletableDeferred<Unit>()
    coEvery { player.skipFrom(any(), any()) } coAnswers { skip.await() }

    send(automation("Rewind"))
    send(automation("Play"))
    verifyNoPlaybackChange()
    skip.complete(Unit)
    shadowOf(Looper.getMainLooper()).idle()

    coVerifyOrder {
      player.skipFrom(ListeningEvent.Type.SkipBack, ListeningEvent.Source.Widget)
      player.playFrom(ListeningEvent.Source.Widget)
    }
  }

  @Test
  fun `automation play is a play from the widget`() {
    send(automation("Play"))

    verify { player.playFrom(ListeningEvent.Source.Widget) }
    verify(exactly = 0) { player.pauseFrom(any()) }
  }

  private fun verifyNoPlaybackChange() {
    verify(exactly = 0) {
      player.playFrom(any())
      player.pauseFrom(any())
      player.play()
      player.pause()
    }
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
