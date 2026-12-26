package voice.features.bookOverview.support

import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.data.BookId
import voice.core.data.repo.FinishedBook
import voice.core.data.repo.ListeningStatsRepo
import voice.core.data.repo.ListeningSummary
import voice.core.data.supporter.SupporterStatus
import voice.core.data.supporter.SupporterStatusStore
import voice.core.settings.SupportCardAnsweredStore
import voice.features.bookOverview.MemoryStore

class SupportCardTest {

  private val now = Instant.parse("2026-11-20T12:00:00Z")
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val answered = MemoryStore(false)

  @Test
  fun `a book finished yesterday, 5 hours on 3 days, the letter is offered`() = runTest {
    assertEquals(
      SupportCardOffer.Now(hoursListened = 5),
      supportCard().offer().first(),
    )
  }

  @Test
  fun `a book finished yesterday and one 5 days ago, the letter is offered`() = runTest {
    assertEquals(
      SupportCardOffer.Now(hoursListened = 5),
      supportCard(finishedAgo = listOf(1.days, 5.days)).offer().first(),
    )
  }

  @Test
  fun `no finished book, no card`() = runTest {
    assertEquals(SupportCardOffer.NotNow, supportCard(finishedAgo = emptyList()).offer().first())
  }

  @Test
  fun `a book finished 5 days ago, no card`() = runTest {
    assertEquals(SupportCardOffer.NotNow, supportCard(finishedAgo = listOf(5.days)).offer().first())
  }

  @Test
  fun `a book finished yesterday, 2 hours listened, no card`() = runTest {
    assertEquals(SupportCardOffer.NotNow, supportCard(listened = 2.hours).offer().first())
  }

  @Test
  fun `a book finished yesterday, listening on 2 days, no card`() = runTest {
    assertEquals(SupportCardOffer.NotNow, supportCard(listeningDays = 2).offer().first())
  }

  @Test
  fun `a supporter, a book finished yesterday, no card`() = runTest {
    assertEquals(
      SupportCardOffer.NotNow,
      supportCard(supporter = SupporterStatus(tipped = true)).offer().first(),
    )
  }

  @Test
  fun `the letter, tap Buy Paul a tea, the card never comes back`() = runTest {
    val supportCard = supportCard()

    supportCard.open()

    assertEquals(SupportCardOffer.NotNow, supportCard.offer().first())
    verify(exactly = 1) { analytics.event("support_open", mapOf("from" to "library_card")) }
  }

  @Test
  fun `the letter, tap No thanks, the card never comes back`() = runTest {
    val supportCard = supportCard()
    supportCard.offer().first()

    supportCard.dismiss()

    assertEquals(SupportCardOffer.NotNow, supportCard.offer().first())
    verify(exactly = 1) {
      analytics.event("support_card", mapOf("action" to "dismiss", "kind" to "letter"))
    }
  }

  @Test
  fun `the support card was dismissed before the update, open the library, no card`() = runTest {
    answered.updateData { true }

    assertEquals(SupportCardOffer.NotNow, supportCard().offer().first())
  }

  private fun supportCard(
    finishedAgo: List<Duration> = listOf(1.days),
    listened: Duration = 5.hours,
    listeningDays: Int = 3,
    supporter: SupporterStatus = SupporterStatus(),
  ): SupportCard {
    return SupportCard(
      answeredStore = SupportCardAnsweredStore(answered.data, answered::updateData),
      supporterStatusStore =
        MemoryStore(supporter).let { SupporterStatusStore(it.data, it::updateData) },
      statsRepo =
        mockk<ListeningStatsRepo> {
          coEvery { summary(any(), any()) } returns
            ListeningSummary(
              listened = listened,
              listeningDays = listeningDays,
              finishedBooks =
                finishedAgo.mapIndexed { index, ago ->
                  FinishedBook(BookId("book$index"), now - ago)
                },
            )
        },
      clock =
        object : Clock {
          override fun now() = now
        },
      analytics = analytics,
    )
  }
}
