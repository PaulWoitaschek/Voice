package voice.features.review

import io.mockk.coEvery
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.repo.BookRepository
import voice.core.data.repo.FinishedBook
import voice.core.data.repo.ListeningStatsRepo
import voice.core.data.repo.ListeningSummary
import voice.core.featureflag.MemoryFeatureFlag
import voice.core.playback.playstate.PlayStateManager
import voice.core.settings.ReviewPromptState
import voice.core.settings.ReviewPromptStateStore

class ReviewPromptControllerTest {

  private val now = Instant.parse("2026-10-07T18:00:00Z")
  private val store = MemoryStore(ReviewPromptState())
  private val playState =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val enabled = MemoryFeatureFlag(true)
  private val force = MemoryFeatureFlag(false)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val statsRepo =
    mockk<ListeningStatsRepo> {
      coEvery { summary(any(), any()) } returns
        ListeningSummary(listened = 0.hours, listeningDays = 0, finishedBooks = emptyList())
    }
  private var books = emptyList<Book>()
  private val bookRepository =
    mockk<BookRepository> {
      coEvery { all() } answers { books }
    }

  private val dune =
    book(
        id = "dune",
        name = "Dune",
        author = "Frank Herbert",
        listenedMinutes = 600,
        durationMinutes = 600,
      )
      .update { it.copy(status = BookCategory.FINISHED) }
  private val hyperion =
    book(
      id = "hyperion",
      name = "Hyperion",
      author = "Dan Simmons",
      listenedMinutes = 60,
      durationMinutes = 600,
    )
  private val emma =
    book(
      id = "emma",
      name = "Emma",
      author = "frank herbert ",
      listenedMinutes = 0,
      durationMinutes = 600,
    )

  private fun TestScope.controller() =
    ReviewPromptController(
      store = ReviewPromptStateStore(store.data, store::updateData),
      listeningStatsRepo = statsRepo,
      bookRepository = bookRepository,
      playStateManager = PlayStateManager(playState),
      appInfoProvider =
        mockk {
          every { installTime } returns Instant.parse("2026-06-01T00:00:00Z")
        },
      clock =
        object : Clock {
          override fun now(): Instant = now
        },
      analytics = analytics,
      enabled = ReviewEnabledFeatureFlag(enabled),
      force = ReviewPromptForceFeatureFlag(force),
      scope = this,
    )

  private fun listenedEnough(finishedBooks: List<FinishedBook> = emptyList()) {
    coEvery { statsRepo.summary(any(), any()) } returns
      ListeningSummary(listened = 6.hours, listeningDays = 4, finishedBooks = finishedBooks)
  }

  @Test
  fun `a finished book is celebrated with the library stats`() = runTest {
    books = listOf(dune, hyperion, emma)
    listenedEnough(finishedBooks = listOf(FinishedBook(dune.id, at = now - 60.seconds)))

    val prompt = controller().prompt()

    assertEquals(
      expected =
        ReviewPrompt(
          headline = ReviewPrompt.Headline.BookFinished(name = "Dune", cover = null),
          stats = ReviewPrompt.Stats(listenedHours = 11, finishedBooks = 1, authors = 2),
          forced = false,
        ),
      actual = prompt,
    )
    assertEquals(expected = 1, actual = store.data.first().asks)
    verify {
      analytics.event("review_prompt_shown", mapOf("trigger" to "book_finished", "ask" to "1"))
    }
    confirmVerified(analytics)
  }

  @Test
  fun `the counted listening shows when it's more than the library knows`() = runTest {
    books = listOf(hyperion)
    coEvery { statsRepo.summary(any(), any()) } returns
      ListeningSummary(listened = 26.hours, listeningDays = 9, finishedBooks = emptyList())

    val prompt = controller().prompt()

    assertEquals(
      expected =
        ReviewPrompt(
          headline = ReviewPrompt.Headline.Milestone,
          stats = ReviewPrompt.Stats(listenedHours = 26, finishedBooks = 0, authors = 1),
          forced = false,
        ),
      actual = prompt,
    )
    verify {
      analytics.event("review_prompt_shown", mapOf("trigger" to "milestone_25", "ask" to "1"))
    }
    confirmVerified(analytics)
  }

  @Test
  fun `a finished book that's gone from the library is not celebrated`() = runTest {
    books = listOf(hyperion)
    listenedEnough(finishedBooks = listOf(FinishedBook(dune.id, at = now - 60.seconds)))

    assertEquals(
      expected = ReviewPrompt.Headline.Milestone,
      actual = controller().prompt()?.headline,
    )
  }

  @Test
  fun `nothing interrupts a story`() = runTest {
    books = listOf(dune)
    listenedEnough()
    playState.value = PlayStateManager.PlayState.Playing(BookId("book"))

    assertNull(controller().prompt())
    assertEquals(expected = ReviewPromptState(), actual = store.data.first())
  }

  @Test
  fun `nothing shows while the feature is off`() = runTest {
    books = listOf(dune)
    listenedEnough()
    enabled.value = false

    assertNull(controller().prompt())
  }

  @Test
  fun `the shown prompt comes back until it's answered`() = runTest {
    books = listOf(dune)
    listenedEnough()
    val controller = controller()

    val prompt = controller.prompt()!!
    assertEquals(expected = prompt, actual = controller.prompt())

    controller.answer(prompt, ReviewAnswer.Later)
    runCurrent()
    assertNull(controller.prompt())
    assertEquals(expected = 1, actual = store.data.first().asks)
  }

  @Test
  fun `rating is remembered`() = runTest {
    books = listOf(dune)
    listenedEnough()
    val controller = controller()

    controller.answer(controller.prompt()!!, ReviewAnswer.Rate)
    runCurrent()

    assertEquals(expected = true, actual = store.data.first().done)
    verify { analytics.event("review_prompt_answer", mapOf("answer" to "rate")) }
  }

  @Test
  fun `asking a question records the answer and snoozes the prompt for 90 days`() = runTest {
    listenedEnough()
    val controller = controller()

    controller.answer(controller.prompt()!!, ReviewAnswer.Question)
    runCurrent()

    assertEquals(expected = now + 90.days, actual = store.data.first().snoozedUntil)
    verify { analytics.event("review_prompt_answer", mapOf("answer" to "question")) }
  }

  @Test
  fun `the flag forces the prompt once, without counting it`() = runTest {
    books = listOf(hyperion)
    coEvery { statsRepo.summary(any(), any()) } returns
      ListeningSummary(listened = 1.minutes, listeningDays = 1, finishedBooks = emptyList())
    force.value = true
    val controller = controller()

    val prompt = controller.prompt()!!
    assertEquals(expected = true, actual = prompt.forced)
    controller.answer(prompt, ReviewAnswer.Rate)
    runCurrent()

    assertNull(controller.prompt())
    assertEquals(expected = ReviewPromptState(), actual = store.data.first())
    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  private fun book(
    id: String,
    name: String,
    author: String?,
    listenedMinutes: Long,
    durationMinutes: Long,
  ): Book {
    val chapter =
      Chapter(
        id = ChapterId("$id-chapter"),
        name = null,
        duration = durationMinutes.minutes.inWholeMilliseconds,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        markData = emptyList(),
        fileSize = 0,
      )
    return Book(
      content =
        BookContent(
          id = BookId(id),
          playbackSpeed = 1F,
          skipSilence = false,
          isActive = true,
          lastPlayedAt = Instant.fromEpochMilliseconds(0),
          addedAt = Instant.fromEpochMilliseconds(0),
          chapters = listOf(chapter.id),
          currentChapter = chapter.id,
          positionInChapter = listenedMinutes.minutes.inWholeMilliseconds,
          status = if (listenedMinutes == 0L) BookCategory.NOT_STARTED else BookCategory.CURRENT,
          gain = 0F,
          metadata =
            BookMetadata(
              name = name,
              author = author,
              album = null,
              title = null,
              genre = null,
              narrator = null,
              series = null,
              part = null,
              cover = null,
              fileLastModified = null,
            ),
        ),
      chapters = listOf(chapter),
      custom = CustomMetadata(BookId(id)),
    )
  }
}
