package voice.features.bookOverview.support

import dev.zacsweers.metro.Inject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import voice.core.analytics.api.Analytics
import voice.core.data.repo.ListeningStatsRepo
import voice.core.data.supporter.SupporterStatusStore
import voice.core.settings.SupportCardAnsweredStore

sealed interface SupportCardOffer {
  data object NotNow : SupportCardOffer

  data class Now(val hoursListened: Int) : SupportCardOffer
}

@Inject
class SupportCard(
  private val answeredStore: SupportCardAnsweredStore,
  private val supporterStatusStore: SupporterStatusStore,
  private val statsRepo: ListeningStatsRepo,
  private val clock: Clock,
  private val analytics: Analytics,
) {

  fun offer(): Flow<SupportCardOffer> {
    return combine(answeredStore.data, supporterStatusStore.data) { answered, supporter ->
      if (answered || supporter.badge != null) return@combine SupportCardOffer.NotNow
      val summary = statsRepo.summary()
      val finished = summary.finishedBooks.firstOrNull()
      // mirror: the same bar as [ReviewPromptPolicy], so Voice only asks listeners who know it
      if (
        finished == null ||
          finished.at < clock.now() - 3.days ||
          summary.listened < 5.hours ||
          summary.listeningDays < 3
      ) {
        return@combine SupportCardOffer.NotNow
      }
      SupportCardOffer.Now(summary.listened.inWholeHours.toInt())
    }
  }

  fun shown() {
    report("show")
  }

  suspend fun open() {
    answeredStore.markAnswered()
    analytics.event("support_open", mapOf("from" to "library_card"))
  }

  suspend fun dismiss() {
    answeredStore.markAnswered()
    report("dismiss")
  }

  private fun report(action: String) {
    analytics.event(
      "support_card",
      mapOf("action" to action, "kind" to "letter"),
    )
  }
}
