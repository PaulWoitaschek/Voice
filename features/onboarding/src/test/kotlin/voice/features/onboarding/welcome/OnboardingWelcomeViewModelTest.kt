package voice.features.onboarding.welcome

import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import voice.core.analytics.api.Analytics
import voice.core.settings.AnalyticsConsentSetting
import voice.core.settings.Setting
import voice.navigation.Destination
import voice.navigation.Navigator

class OnboardingWelcomeViewModelTest {

  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val analyticsConsent = Setting(false)
  private val viewModel =
    OnboardingWelcomeViewModel(
      navigator = navigator,
      analyticsConsentSetting = AnalyticsConsentSetting(analyticsConsent),
      appInfoProvider = mockk(),
      analytics = analytics,
    )

  @Test
  fun `continuing with analytics stores the consent before starting`() {
    viewModel.onContinueWithAnalytics()

    assertEquals(expected = true, actual = analyticsConsent.value)
    verify {
      analytics.event("onboarding_start")
      navigator.goTo(Destination.OnboardingExplanation)
    }
  }

  @Test
  fun `continuing without analytics withdraws an earlier consent`() {
    analyticsConsent.value = true

    viewModel.onContinueWithoutAnalytics()

    assertEquals(expected = false, actual = analyticsConsent.value)
    verify(exactly = 0) { analytics.event("onboarding_start") }
    verify { navigator.goTo(Destination.OnboardingExplanation) }
  }
}
