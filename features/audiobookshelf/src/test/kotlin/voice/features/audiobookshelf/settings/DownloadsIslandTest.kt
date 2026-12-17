package voice.features.audiobookshelf.settings

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.audiobookshelf.download.DownloadStorage
import voice.core.audiobookshelf.download.DownloadStorageState
import voice.core.data.BookId
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
class DownloadsIslandTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `downloads on the SD card show their size on the SD card`() {
    setContent(DownloadStorageState(DownloadStorage.SdCard, sdCardPresent = true))

    compose.onNodeWithText("on the SD card", substring = true).assertExists()
    compose.onNodeWithText("on this device", substring = true).assertDoesNotExist()
  }

  @Test
  fun `downloads on the phone show their size on this device`() {
    setContent(DownloadStorageState(DownloadStorage.Phone, sdCardPresent = true))

    compose.onNodeWithText("on this device", substring = true).assertExists()
  }

  @Test
  fun `with the SD card chosen and pulled a failed download says to insert the SD card`() {
    setContent(
      DownloadStorageState(DownloadStorage.SdCard, sdCardPresent = false),
      BookDownloadState.Failed,
    )

    compose.onNodeWithText("SD card not found").assertExists()
    compose.onNodeWithText("Insert the SD card to download").assertExists()
    compose.onNodeWithContentDescription("Download again").assertDoesNotExist()
  }

  private fun setContent(
    storage: DownloadStorageState,
    state: BookDownloadState = BookDownloadState.Downloaded(bytes = 1_200_000_000),
  ) {
    compose.setContent {
      VoiceTheme {
        DownloadsIsland(
          viewState =
            AudiobookshelfSettingsViewState(
              serverName = "server",
              username = "user",
              status = ServerStatus.Connected,
              libraries = null,
              librariesUnavailable = false,
              usedBytes = 1_200_000_000,
              downloads = listOf(DownloadViewState(BookId("abs://item/1"), "Book", null, state)),
              downloadOverMobileData = false,
              storage = storage,
              confirmSignOut = false,
            ),
          onDownloadOverMobileDataChange = {},
          onRemoveDownload = {},
          onRetryDownload = {},
          onRemoveDownloads = {},
          onStorageSelect = {},
        )
      }
    }
  }
}
