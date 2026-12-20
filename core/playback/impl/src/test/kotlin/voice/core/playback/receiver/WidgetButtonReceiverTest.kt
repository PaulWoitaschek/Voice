package voice.core.playback.receiver

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Instant
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import voice.core.common.rootGraph
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.playback.MemoryDataStore
import voice.core.playback.PlayerControllerImpl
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
  private var currentBookId: BookId? = book.id
  private lateinit var selection: CurrentBookStore
  private val player =
    mockk<PlayerControllerImpl>(relaxUnitFun = true) {
      every { connection } returns
        mockk {
          coEvery { withController(any()) } coAnswers
            {
              firstArg<suspend (MediaController) -> Unit>()(mockk())
            }
        }
    }
  private val bookRepository =
    mockk<BookRepository> {
      coEvery { get(book.id) } returns book
    }

  @BeforeTest
  fun setUp() {
    rootGraph =
      object : WidgetButtonReceiver.Graph {
        override fun inject(target: WidgetButtonReceiver) {
          target.player = player
          target.bookRepository = bookRepository
          selection = CurrentBookStore(MemoryDataStore(currentBookId))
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
  fun `start over without a current book does not connect`() {
    currentBookId = null
    send(intents.startOver())
    verify(exactly = 0) {
      val _ = player.connection
    }
  }

  @Test
  fun `start over does not play a book selected while connecting`() {
    coEvery { player.connection.withController(any()) } coAnswers
      {
        selection.updateData { BookId("other") }
        firstArg<suspend (MediaController) -> Unit>()(mockk())
      }
    send(intents.startOver())
    verify(exactly = 0) {
      player.setPosition(any(), any(), any(), any())
      player.play(any())
    }
  }

  @Test
  fun `start over is recorded as coming from the widget`() {
    send(intents.startOver())

    verify {
      player.setPosition(
        0,
        book.chapters.first().id,
        ListeningEvent.Type.Seek,
        ListeningEvent.Source.Widget,
      )
    }
  }

  @Test
  fun `the book paused for another one is recorded as paused from the widget`() {
    currentBookId = BookId("other")

    send(intents.playBook(book.id))

    verify { player.pauseIfCurrentBookDifferentFrom(book.id, ListeningEvent.Source.Widget) }
  }

  @Test
  fun `fast forward on the widget skips from the widget and sends no play`() {
    send(intents.fastForward())

    verify { player.fastForward(ListeningEvent.Source.Widget) }
    verify(exactly = 0) {
      player.play(any())
      player.playPause(any())
    }
  }

  @Test
  fun `rewind on the widget skips back from the widget and sends no play`() {
    send(intents.rewind())

    verify { player.rewind(ListeningEvent.Source.Widget) }
    verify(exactly = 0) {
      player.play(any())
      player.playPause(any())
    }
  }

  @Test
  fun `automation rewind skips back from the widget and sends no play`() {
    send(automation("Rewind"))

    verify { player.rewind(ListeningEvent.Source.Widget) }
    verify(exactly = 0) {
      player.play(any())
      player.playPause(any())
    }
  }

  @Test
  fun `automation rewind, then play, plays from the widget after the skip back`() {
    send(automation("Rewind"))
    send(automation("Play"))

    verifyOrder {
      player.rewind(ListeningEvent.Source.Widget)
      player.play(ListeningEvent.Source.Widget)
    }
  }

  @Test
  fun `automation play is a play from the widget`() {
    send(automation("Play"))

    verify { player.play(ListeningEvent.Source.Widget) }
    verify(exactly = 0) { player.playPause(any()) }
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
