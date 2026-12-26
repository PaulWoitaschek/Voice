package voice.features.review

import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import voice.core.settings.DurationInHoursSerializer
import voice.core.settings.DurationInMillisecondsSerializer
import voice.core.settings.EpochMillisecondsSerializer

@Serializable
data class ReviewPromptState(
  val asks: Int = 0,
  @SerialName("lastAskedAtMillis")
  @Serializable(with = EpochMillisecondsSerializer::class)
  val lastAskedAt: Instant? = null,
  @SerialName("listenedAtLastAskMillis")
  @Serializable(with = DurationInMillisecondsSerializer::class)
  val listenedAtLastAsk: Duration = Duration.ZERO,
  @SerialName("celebratedMilestoneHours")
  @Serializable(with = DurationInHoursSerializer::class)
  val celebratedMilestone: Duration = Duration.ZERO,
  @SerialName("snoozedUntilMillis")
  @Serializable(with = EpochMillisecondsSerializer::class)
  val snoozedUntil: Instant? = null,
  val done: Boolean = false,
)
