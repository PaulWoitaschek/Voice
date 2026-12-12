package voice.features.bookOverview.bottomSheet

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.ui.VoiceTheme
import voice.features.bookOverview.overview.BookOverviewItemViewState

@RunWith(AndroidJUnit4::class)
class BookActionsContentTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `with the SD card chosen and pulled a failed download says to insert the SD card`() {
    setContent(needsSdCard = true)

    compose.onNodeWithText("Insert the SD card to download").assertExists()
    compose.onNodeWithText("The download didn't finish").assertDoesNotExist()
  }

  @Test
  fun `a failed download with the SD card in place says it didn't finish`() {
    setContent(needsSdCard = false)

    compose.onNodeWithText("The download didn't finish").assertExists()
  }

  private fun setContent(needsSdCard: Boolean) {
    compose.setContent {
      VoiceTheme {
        BookActionsContent(
          book =
            BookOverviewItemViewState(
              name = "Book",
              author = null,
              cover = null,
              progress = 0F,
              id = BookId("abs://item/1"),
              remainingTime = "1h",
            ),
          source = null,
          download = BookDownloadState.Failed,
          bookSize = 0,
          needsSdCard = needsSdCard,
          category = BookCategory.NOT_STARTED,
          items = listOf(BottomSheetItem.RetryDownload, BottomSheetItem.RemoveDownload),
          onItemClick = {},
          onStatusChange = {},
        )
      }
    }
  }
}
