package voice.features.folderPicker.addcontent

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
class FolderHelpCardTest {

  @get:Rule val compose = createComposeRule()

  private val tip =
    "Voice plays audiobook files from your phone. LibriVox has thousands of free ones to download."
  private var libriVoxClicks = 0

  @Test
  fun `the test group can open LibriVox or find free audio series`() {
    var opened = 0
    setContent(onFindFreeBooks = { opened++ })

    compose.onNodeWithText(tip).performFirstLinkClick()
    assertEquals(expected = 1, actual = libriVoxClicks)
    assertEquals(expected = 0, actual = opened)

    compose.onNodeWithText("Find free audio series").performClick()

    assertEquals(expected = 1, actual = opened)
  }

  @Test
  fun `the control group can open LibriVox without a series button`() {
    setContent(onFindFreeBooks = null)

    compose.onNodeWithText(tip).performFirstLinkClick()
    assertEquals(expected = 1, actual = libriVoxClicks)
    compose.onAllNodesWithText("Find free audio series").assertCountEquals(0)
  }

  private fun setContent(onFindFreeBooks: (() -> Unit)?) {
    compose.setContent {
      VoiceTheme {
        FolderHelpCard(
          help = FolderHelp.PickerClosed,
          answer = FolderHelpAnswer.NoFiles,
          onAnswer = {},
          onLibriVox = { libriVoxClicks++ },
          onSurvey = {},
          onFindFreeBooks = onFindFreeBooks,
        )
      }
    }
  }
}
