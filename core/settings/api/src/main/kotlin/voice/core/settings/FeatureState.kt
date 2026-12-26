package voice.core.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

class OnboardingCompletedStore(
  val data: Flow<Boolean>,
  private val update: Update<Boolean>,
) {
  suspend fun markCompleted() {
    val _ = update { true }
  }
}

class SupportCardAnsweredStore(
  val data: Flow<Boolean>,
  private val update: Update<Boolean>,
) {
  suspend fun markAnswered() {
    val _ = update { true }
  }
}

class HandledSurveysStore(
  val data: Flow<Map<String, Long>>,
  private val update: Update<Map<String, Long>>,
) {
  suspend fun markHandled(url: String, epochDay: Long) {
    val _ = update { it + (url to epochDay) }
  }
}

@Serializable
enum class FindBooksGroup {
  None,
  Layouts,
  FindBooks,
}

class FindBooksGroupStore(
  val data: Flow<FindBooksGroup?>,
  private val update: Update<FindBooksGroup?>,
) {
  suspend fun assignIfUnset(group: FindBooksGroup) {
    val _ = update { it ?: group }
  }
}

class AmountOfBatteryOptimizationRequestedStore(
  val data: Flow<Int>,
  private val update: Update<Int>,
) {
  suspend fun recordRequest() {
    val _ = update { it + 1 }
  }
}

class ReviewPromptStateStore(
  val data: Flow<ReviewPromptState>,
  private val update: Update<ReviewPromptState>,
) {
  suspend fun updatePrompt(transform: (ReviewPromptState) -> ReviewPromptState) {
    val _ = update { transform(it) }
  }
}
