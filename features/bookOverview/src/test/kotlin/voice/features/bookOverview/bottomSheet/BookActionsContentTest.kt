package voice.features.bookOverview.bottomSheet

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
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
  fun `library, a free book, open the book menu, from LibriVox, download and remove from library`() {
    val clicked = mutableListOf<BottomSheetItem>()
    setContent(
      source = BookSource.LibriVox(BookSource.Download.None),
      download = BookDownloadState.NotDownloaded,
      items =
        listOf(BottomSheetItem.Download, BottomSheetItem.Hide, BottomSheetItem.RemoveFromLibrary),
      onItemClick = clicked::add,
    )

    compose.onNodeWithText("From LibriVox").assertExists()
    compose.onNodeWithText("Download").assertExists()
    compose.onNodeWithText("Hide from library").assertExists()
    compose.onNodeWithText("Remove from library").performScrollTo().performClick()

    assertEquals(expected = listOf(BottomSheetItem.RemoveFromLibrary), actual = clicked)
  }

  @Test
  fun `a downloaded free book says from LibriVox and downloaded`() {
    setContent(
      source = BookSource.LibriVox(BookSource.Download.Done),
      download = BookDownloadState.Downloaded(bytes = 10),
      items = listOf(BottomSheetItem.RemoveDownload, BottomSheetItem.RemoveFromLibrary),
    )

    compose.onNodeWithText("From LibriVox · downloaded").assertExists()
  }

  @Test
  fun `library, an audio series, open the book menu, free audio series, download and remove from library`() {
    val clicked = mutableListOf<BottomSheetItem>()
    setContent(
      source = BookSource.AudioSeries(BookSource.Download.None),
      download = BookDownloadState.NotDownloaded,
      items =
        listOf(BottomSheetItem.Download, BottomSheetItem.Hide, BottomSheetItem.RemoveFromLibrary),
      onItemClick = clicked::add,
    )

    compose.onNodeWithText("Free audio series").assertExists()
    compose.onNodeWithText("Download").assertExists()
    compose.onNodeWithText("Hide from library").assertExists()
    compose.onNodeWithText("Remove from library").performScrollTo().performClick()

    assertEquals(expected = listOf(BottomSheetItem.RemoveFromLibrary), actual = clicked)
  }

  @Test
  fun `a downloaded series says free audio series and downloaded`() {
    setContent(
      source = BookSource.AudioSeries(BookSource.Download.Done),
      download = BookDownloadState.Downloaded(bytes = 10),
      items = listOf(BottomSheetItem.RemoveDownload, BottomSheetItem.RemoveFromLibrary),
    )

    compose.onNodeWithText("Free audio series · downloaded").assertExists()
  }

  @Test
  fun `with the SD card chosen and pulled a failed download says to insert the SD card`() {
    setFailedContent(needsSdCard = true)

    compose.onNodeWithText("Insert the SD card to download").assertExists()
    compose.onNodeWithText("The download didn't finish").assertDoesNotExist()
  }

  @Test
  fun `a failed download with the SD card in place says it didn't finish`() {
    setFailedContent(needsSdCard = false)

    compose.onNodeWithText("The download didn't finish").assertExists()
  }

  private fun setFailedContent(needsSdCard: Boolean) {
    setContent(
      source = null,
      download = BookDownloadState.Failed,
      items = listOf(BottomSheetItem.RetryDownload, BottomSheetItem.RemoveDownload),
      needsSdCard = needsSdCard,
    )
  }

  private fun setContent(
    source: BookSource?,
    download: BookDownloadState,
    items: List<BottomSheetItem>,
    needsSdCard: Boolean = false,
    onItemClick: (BottomSheetItem) -> Unit = {},
  ) {
    compose.setContent {
      VoiceTheme {
        BookActionsContent(
          book =
            BookOverviewItemViewState(
              name = "Emma",
              author = "Jane Austen",
              cover = null,
              progress = 0F,
              id =
                if (source is BookSource.AudioSeries) BookId("podcast://series/emma")
                else BookId("librivox://item/emma"),
              remainingTime = "10:00:00",
            ),
          source = source,
          download = download,
          bookSize = 0,
          needsSdCard = needsSdCard,
          category = BookCategory.NOT_STARTED,
          items = items,
          onItemClick = onItemClick,
          onStatusChange = {},
        )
      }
    }
  }
}
