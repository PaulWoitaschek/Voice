package voice.features.bookOverview.survey

import dev.zacsweers.metro.Inject
import java.net.URLEncoder
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.toJavaInstant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import voice.core.analytics.api.Analytics
import voice.core.common.AppInfoProvider
import voice.core.settings.HandledSurveysStore

@Inject
class Survey(
  private val surveyUrlFeatureFlag: SurveyUrlFeatureFlag,
  private val handledSurveysStore: HandledSurveysStore,
  private val localSurvey: LocalSurvey,
  private val clock: Clock,
  private val zone: () -> ZoneId,
  private val appInfoProvider: AppInfoProvider,
  private val analytics: Analytics,
) {

  fun url(): Flow<String?> {
    return combine(surveyUrlFeatureFlag.flow, handledSurveysStore.data) { remoteUrl, handled ->
      // product: one a day at most, so dismissing a survey doesn't bring up the next one right away
      if (today() in handled.values) {
        null
      } else {
        listOfNotNull(remoteUrl.value.ifEmpty { null }, localSurvey.url()).firstOrNull {
          it !in handled
        }
      }
    }
  }

  suspend fun open(url: String): String {
    handled(url, action = "open")
    // format: named like the hidden fields of the Tally forms, which fill them from the query
    val params =
      listOf(
          "app_version" to appInfoProvider.versionName,
          "source" to (appInfoProvider.installer ?: "unknown"),
          "days_installed" to (clock.now() - appInfoProvider.installTime).inWholeDays.toString(),
        )
        .joinToString(separator = "&") { (key, value) ->
          "$key=${URLEncoder.encode(value, "UTF-8")}"
        }
    val separator = if ('?' in url) '&' else '?'
    return "$url$separator$params"
  }

  suspend fun dismiss(url: String) {
    handled(url, action = "dismiss")
  }

  private suspend fun handled(
    url: String,
    action: String,
  ) {
    handledSurveysStore.markHandled(url, today())
    analytics.event(name = "survey_card", params = mapOf("action" to action))
  }

  private fun today(): Long = clock.now().toJavaInstant().atZone(zone()).toLocalDate().toEpochDay()
}
