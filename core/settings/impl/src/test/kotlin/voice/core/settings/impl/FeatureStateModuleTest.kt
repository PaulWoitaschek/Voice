package voice.core.settings.impl

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.datastore.StoreFactory
import voice.core.settings.FindBooksGroup
import voice.core.settings.ReviewPromptState

@RunWith(AndroidJUnit4::class)
class FeatureStateModuleTest {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val factory = StoreFactory(Json.Default, application)

  @Test
  fun `completing onboarding keeps the support card answer`() = runTest {
    application.saved("supportCardAnswered", "true")
    val onboarding = FeatureStateModule.onboardingCompleted(factory)

    assertEquals(false, onboarding.data.first())
    onboarding.markCompleted()

    assertEquals("true", File(application.filesDir, "datastore/onboardingCompleted").readText())
    assertEquals(true, FeatureStateModule.supportCardAnswered(factory).data.first())
  }

  @Test
  fun `handling another survey keeps the earlier survey date`() = runTest {
    application.saved("handledSurveys", """{"first":41}""")
    val surveys = FeatureStateModule.handledSurveys(factory)

    surveys.markHandled("next", 42)

    assertEquals(mapOf("first" to 41L, "next" to 42L), surveys.data.first())
  }

  @Test
  fun `a later assignment keeps the first group`() = runTest {
    application.saved("findBooksGroup", "\"Layouts\"")
    val group = FeatureStateModule.findBooksGroup(factory)

    group.assignIfUnset(FindBooksGroup.FindBooks)

    assertEquals(FindBooksGroup.Layouts, group.data.first())
  }

  @Test
  fun `the next battery request adds to the saved count`() = runTest {
    val count = application.saved("amountOfBatteryOptimizationsRequestedStore", "2")

    FeatureStateModule.batteryOptimizationRequests(factory).recordRequest()

    assertEquals("3", count.readText())
  }

  private fun reviewPromptState() = FeatureStateModule.reviewPromptState(factory, application)

  @Test
  fun `a shown review dialog means the review prompt is done`() = runTest {
    val oldFile = application.saved("reviewDialogShown", "true")

    assertEquals(
      expected = ReviewPromptState(done = true),
      actual = reviewPromptState().data.first(),
    )
    assertEquals(expected = false, actual = oldFile.exists())
  }

  @Test
  fun `a review dialog not shown yet keeps the review prompt open`() = runTest {
    val oldFile = application.saved("reviewDialogShown", "false")

    assertEquals(expected = ReviewPromptState(), actual = reviewPromptState().data.first())
    assertEquals(expected = false, actual = oldFile.exists())
  }

  @Test
  fun `the review prompt ignores preferences without a legacy file`() = runTest {
    val preferences =
      application.getSharedPreferences(
        "${application.packageName}_preferences",
        Context.MODE_PRIVATE,
      )
    preferences.edit { putBoolean("reviewDialogShown", true) }

    assertEquals(expected = ReviewPromptState(), actual = reviewPromptState().data.first())
    assertEquals(true, preferences.contains("reviewDialogShown"))
  }
}
