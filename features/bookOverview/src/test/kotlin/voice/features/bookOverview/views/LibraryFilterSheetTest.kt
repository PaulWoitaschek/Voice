package voice.features.bookOverview.views

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.ui.VoiceTheme
import voice.features.bookOverview.overview.BookOverviewViewState
import voice.features.bookOverview.overview.LibrarySource
import voice.features.bookOverview.overview.LibrarySourceViewState

@RunWith(AndroidJUnit4::class)
class LibraryFilterSheetTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `a folder and a server library both named audiobooks and both shown tell where they come from`() {
    setContent(folderShown = true)

    compose.onAllNodesWithText("Audiobooks").assertCountEquals(2)
    compose
      .onNode(hasText("Audiobooks") and hasContentDescription("Audiobooks, On this device"))
      .assertIsSelected()
    compose
      .onNode(hasText("Audiobooks") and hasContentDescription("Audiobooks, Audiobookshelf"))
      .assertIsSelected()
  }

  @Test
  fun `a feed chip shows the feed name and announces the source`() {
    setContent(folderShown = true)

    compose
      .onNode(hasText("Babylon Berlin") and hasContentDescription("Babylon Berlin, RSS feed"))
      .assertIsSelected()
  }

  @Test
  fun `a folder chip that is off still tells where it comes from`() {
    setContent(folderShown = false)

    compose
      .onNode(hasText("Audiobooks") and hasContentDescription("Audiobooks, On this device"))
      .assertIsNotSelected()
  }

  @Test
  fun `not downloaded keeps its check when it is on`() {
    setContent(folderShown = true)

    compose
      .onNodeWithText("Not downloaded · 3")
      .assertIsSelected()
      .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
  }

  private fun setContent(folderShown: Boolean) {
    compose.setContent {
      VoiceTheme {
        LibraryFilterContent(
          viewState =
            BookOverviewViewState.Loading.copy(
              notDownloadedBookCount = 3,
              showNotDownloadedBooks = true,
              sources =
                listOf(
                  LibrarySourceViewState(
                    LibrarySource.Folder("content://audiobooks"),
                    name = "Audiobooks",
                    shown = folderShown,
                  ),
                  LibrarySourceViewState(
                    LibrarySource.ServerLibrary("library"),
                    name = "Audiobooks",
                    shown = true,
                  ),
                  LibrarySourceViewState(
                    LibrarySource.RssFeed("berlin"),
                    name = "Babylon Berlin",
                    shown = true,
                  ),
                ),
            ),
          onGroupingChange = {},
          showHiddenBooksSwitch = false,
          showNotDownloadedBooksSwitch = true,
          onShowHiddenBooksChange = {},
          onShowNotDownloadedBooksChange = {},
          onSourceChange = { _, _ -> },
        )
      }
    }
  }
}
