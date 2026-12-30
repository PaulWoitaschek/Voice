package voice.features.folderPicker.addcontent

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
class ContentTypeChoicesTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `the test group can find audio series and add RSS feeds after Audiobookshelf`() {
    setContent(showAudioSeries = true)

    val server = compose.onNodeWithText("Connect Audiobookshelf").getUnclippedBoundsInRoot()
    val freeBooks = compose.onNodeWithText("Find free audio series").getUnclippedBoundsInRoot()
    val feeds = compose.onNodeWithText("Add RSS feed").getUnclippedBoundsInRoot()
    assertTrue(freeBooks.top >= server.bottom)
    assertTrue(feeds.top >= freeBooks.bottom)
  }

  @Test
  fun `add books, control group, the choices are like today`() {
    setContent(showAudioSeries = false)

    compose.onNodeWithText("Connect Audiobookshelf").assertExists()
    compose.onAllNodesWithText("Find free audio series").assertCountEquals(0)
    compose.onNodeWithText("Add RSS feed").assertDoesNotExist()
  }

  private fun setContent(showAudioSeries: Boolean) {
    compose.setContent {
      VoiceTheme {
        Column {
          ContentTypeChoices(
            onAdd = { _, _ -> },
            onFolderPickerCancel = {},
            onNoPicker = {},
            onConnectAudiobookshelf = {},
            showAudioSeries = showAudioSeries,
            onFindFreeBooks = {},
            onAddRssFeed = {},
          )
        }
      }
    }
  }
}
