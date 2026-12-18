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

  private val libriVoxTip =
    "Voice plays audiobook files from your phone. LibriVox has thousands of free ones to download."
  private val freeBooksTip =
    "Voice plays audiobook files from your phone. No files yet? Start with a free classic."

  @Test
  fun `the help card, test group, no audiobooks yet, the tip has the button find free audiobooks`() {
    var opened = 0
    setContent(onFindFreeBooks = { opened++ })

    compose.onNodeWithText(freeBooksTip).assertExists()
    compose.onAllNodesWithText(libriVoxTip).assertCountEquals(0)
    compose.onNodeWithText("Find free audiobooks").performClick()

    assertEquals(expected = 1, actual = opened)
  }

  @Test
  fun `the help card, control group, no audiobooks yet, the tip is like today`() {
    setContent(onFindFreeBooks = null)

    compose.onNodeWithText(libriVoxTip).assertExists()
    compose.onAllNodesWithText("Find free audiobooks").assertCountEquals(0)
  }

  private fun setContent(onFindFreeBooks: (() -> Unit)?) {
    compose.setContent {
      VoiceTheme {
        FolderHelpCard(
          help = FolderHelp.PickerClosed,
          answer = FolderHelpAnswer.NoFiles,
          onAnswer = {},
          onLibriVox = {},
          onSurvey = {},
          onFindFreeBooks = onFindFreeBooks,
        )
      }
    }
  }
}
