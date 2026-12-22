package voice.core.freebooks

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.data.BookId
import voice.core.data.ListeningSession
import voice.core.data.repo.ListeningStatsRepo
import voice.core.data.store.CurrentBookStore
import voice.core.store.Store

class FreeBookListeningTrackerTest {

  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val sessions = MutableStateFlow(emptyList<ListeningSession>())
  private val repo = mockk<ListeningStatsRepo> { every { sessions() } returns sessions }
  private val emma = BookId("podcast://series/emma")
  private val currentBookStore = CurrentBookStore(Store<BookId?>(emma)) { true }

  @Test
  fun `an audio series, listened to for more than 30 minutes, counts one time`() = runTest {
    start()

    listened(session(emma, 20.minutes))
    listened(session(emma, 20.minutes), session(emma, 11.minutes))
    listened(session(emma, 20.minutes), session(emma, 40.minutes))

    verify(exactly = 1) {
      analytics.event("free_book_listened_30_min", mapOf("kind" to "series"))
    }
  }

  @Test
  fun `listening to a personal feed does not count towards the catalog experiment`() = runTest {
    val book = BookId("podcast://series/rss/one/1")
    currentBookStore.selectPlaying(book)
    start()
    listened(session(book, 31.minutes))
    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `an audio series under 30 minutes doesn't count`() = runTest {
    start()

    listened(session(emma, 29.minutes))

    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `a book from a folder doesn't count`() = runTest {
    start()

    listened(session(BookId("content://folder/book"), 45.minutes))

    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `a book that passed 30 minutes before this start doesn't count again`() = runTest {
    sessions.value = listOf(session(emma, 45.minutes))
    start()

    listened(session(emma, 50.minutes))

    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `an audio series that plays after a book from a folder counts`() = runTest {
    currentBookStore.selectPlaying(BookId("content://folder/book"))
    start()

    currentBookStore.selectPlaying(emma)
    listened(session(emma, 20.minutes))
    listened(session(emma, 31.minutes))

    verify(exactly = 1) {
      analytics.event("free_book_listened_30_min", mapOf("kind" to "series"))
    }
  }

  @Test
  fun `a book from a folder that plays doesn't read the sessions`() = runTest {
    currentBookStore.selectPlaying(BookId("content://folder/book"))
    start()

    verify(exactly = 0) {
      val _ = repo.sessions()
    }
  }

  private fun TestScope.start() {
    FreeBookListeningTracker(analytics, backgroundScope, currentBookStore, repo).onAppStart(mockk())
    testScheduler.runCurrent()
  }

  private fun TestScope.listened(vararg sessions: ListeningSession) {
    this@FreeBookListeningTrackerTest.sessions.value = sessions.toList()
    testScheduler.runCurrent()
  }

  private var nextId = 1L

  private fun session(
    bookId: BookId,
    listened: Duration,
  ) =
    ListeningSession(
      bookId = bookId,
      startedAtMillis = 0,
      endedAtMillis = 0,
      listenedMillis = listened.inWholeMilliseconds,
      audioMillis = listened.inWholeMilliseconds,
      utcOffsetSeconds = 0,
      reachedEnd = false,
      id = nextId++,
    )
}
