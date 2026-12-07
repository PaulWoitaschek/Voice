package voice.features.bookOverview.splitBook

import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import voice.core.analytics.api.Analytics
import voice.core.data.BookId
import voice.core.scanner.BookSplitter
import voice.core.scanner.MediaScanTrigger

@RunWith(AndroidJUnit4::class)
class LibrarySplitterTest {

  private val bookSplitter = mockk<BookSplitter>(relaxUnitFun = true)
  private val mediaScanTrigger = mockk<MediaScanTrigger>(relaxUnitFun = true)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val splitter = LibrarySplitter(bookSplitter, mediaScanTrigger, analytics)
  private val woolf = "file:///audiobooks/Woolf".toUri()

  @Test
  fun `in the library, Woolf just split into two books, a tap on undo makes Woolf one book again`() =
    runTest {
      splitter.changes.test {
        splitter.split(BookId(woolf), count = 2)
        val change = awaitItem()
        assertEquals(expected = SplitOrJoined(folder = woolf, splitInto = 2), actual = change)

        splitter.undo(change)
      }

      coVerifyOrder {
        bookSplitter.split(BookId(woolf))
        bookSplitter.join(woolf)
      }
      verify(exactly = 2) { mediaScanTrigger.scan(restartIfScanning = true) }
      verify(exactly = 1) { analytics.event("books_split", mapOf("from" to "library")) }
    }

  @Test
  fun `in the library, a series just joined, a tap on undo brings its books back`() = runTest {
    splitter.changes.test {
      splitter.join(woolf)
      val change = awaitItem()
      assertEquals(expected = SplitOrJoined(folder = woolf, splitInto = null), actual = change)

      splitter.undo(change)
    }

    coVerify { bookSplitter.split(BookId(woolf)) }
    verify(exactly = 1) { analytics.event("books_joined", mapOf("from" to "library")) }
  }
}
