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
  fun `add books, test group, find free audio series comes after connect Audiobookshelf`() {
    setContent(onFindFreeBooks = {})

    val server = compose.onNodeWithText("Connect Audiobookshelf").getUnclippedBoundsInRoot()
    val freeBooks = compose.onNodeWithText("Find free audio series").getUnclippedBoundsInRoot()
    assertTrue(freeBooks.top >= server.bottom)
  }

  @Test
  fun `add books, control group, the choices are like today`() {
    setContent(onFindFreeBooks = null)

    compose.onNodeWithText("Connect Audiobookshelf").assertExists()
    compose.onAllNodesWithText("Find free audio series").assertCountEquals(0)
    compose.onNodeWithText("Add RSS feed").assertDoesNotExist()
  }

  @Test
  fun `listeners with just a feed link can skip the folder picker`() {
    setContent(onFindFreeBooks = null, onAddRssFeed = {})

    compose.onNodeWithText("Add RSS feed").assertExists()
    compose.onNodeWithText("Find free audio series").assertDoesNotExist()
  }

  private fun setContent(onFindFreeBooks: (() -> Unit)?, onAddRssFeed: (() -> Unit)? = null) {
    compose.setContent {
      VoiceTheme {
        Column {
          ContentTypeChoices(
            onAdd = { _, _ -> },
            onFolderPickerCancel = {},
            onNoPicker = {},
            onConnectAudiobookshelf = {},
            onFindFreeBooks = onFindFreeBooks,
            onAddRssFeed = onAddRssFeed,
          )
        }
      }
    }
  }
}
