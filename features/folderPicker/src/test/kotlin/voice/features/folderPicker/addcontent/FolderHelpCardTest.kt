package voice.features.folderPicker.addcontent

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
class FolderHelpCardTest {

  @get:Rule val compose = createComposeRule()

  private val tip = "Voice plays audiobook files from your phone, like MP3 or M4B."

  @Test
  fun `the help card offers free audio series to the test group`() {
    var opened = 0
    setContent(onFindFreeBooks = { opened++ })

    compose.onNodeWithText(tip).assertExists()
    compose.onNodeWithText("Find free audio series").performClick()

    assertEquals(expected = 1, actual = opened)
  }

  @Test
  fun `the help card only explains local files for the control group`() {
    setContent(onFindFreeBooks = null)

    compose.onNodeWithText(tip).assertExists()
    compose.onAllNodesWithText("Find free audio series").assertCountEquals(0)
  }

  private fun setContent(onFindFreeBooks: (() -> Unit)?) {
    compose.setContent {
      VoiceTheme {
        FolderHelpCard(
          help = FolderHelp.PickerClosed,
          answer = FolderHelpAnswer.NoFiles,
          onAnswer = {},
          onSurvey = {},
          onFindFreeBooks = onFindFreeBooks,
        )
      }
    }
  }
}
