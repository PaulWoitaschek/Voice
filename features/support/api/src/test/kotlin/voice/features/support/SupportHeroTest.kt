package voice.features.support

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.data.supporter.SupporterBadge
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
class SupportHeroTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `a listener with a badge sees the letter from Paul`() {
    showHero(SupporterBadge.TipJar)

    compose.onNodeWithText("Thank you for helping me", substring = true).assertExists()
    compose.onNodeWithText("— Paul").assertExists()
    compose.onNodeWithText("More than 250 listeners have supported Voice").assertExists()
    compose.onNodeWithText("Voice is free", substring = true).assertDoesNotExist()
    compose.onNodeWithText("Monthly support", substring = true).assertDoesNotExist()
  }

  @Test
  fun `a listener without a badge sees how support helps`() {
    showHero(null)

    compose.onNodeWithText("Voice is free", substring = true).assertExists()
    compose.onNodeWithText("Monthly support", substring = true).assertExists()
    compose.onNodeWithText("More than 250 listeners have supported Voice").assertExists()
    compose.onNodeWithText("Thank you for helping me", substring = true).assertDoesNotExist()
  }

  private fun showHero(badge: SupporterBadge?) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      VoiceTheme {
        SupportHero(badge = badge, supporterSince = null, supporterCount = 250)
      }
    }
  }
}
