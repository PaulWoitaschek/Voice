package voice.features.bookOverview.views

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.data.BookId
import voice.core.ui.VoiceTheme
import voice.features.bookOverview.overview.BookOverviewViewState
import voice.features.bookOverview.select.SelectionViewState

@RunWith(AndroidJUnit4::class)
class LibraryActionsTest {

  @get:Rule val compose = createComposeRule()

  private var clicks = 0

  @Test
  fun `only the other tab opens Discover from the library`() {
    setContent(showDiscover = true)
    compose.onNodeWithText("Library").assertIsSelected().performClick()
    assertEquals(0, clicks)
    compose.onNodeWithText("Discover").performClick()
    assertEquals(1, clicks)
  }

  @Test
  fun `when Discover is hidden the entire bar disappears`() {
    setContent(showDiscover = false)
    compose.onNodeWithText("Library").assertDoesNotExist()
    compose.onNodeWithText("Discover").assertDoesNotExist()
    compose.onNodeWithContentDescription("Settings").assertExists()
  }

  @Test
  fun `the selection toolbar replaces bottom navigation`() {
    setContent(
      showDiscover = true,
      selection = SelectionViewState(setOf(BookId("one")), allSelected = true, allHidden = false),
    )
    compose.onNodeWithText("Library").assertDoesNotExist()
    compose.onNodeWithText("Discover").assertDoesNotExist()
  }

  @Test
  fun `sign in to sync appears above the greeting and opens sign-in`() {
    setContent(showSignInToSync = true)
    val action = compose.onNodeWithText("Sign in to sync")
    val greeting =
      compose.onNode(hasText("Hello,", substring = true) or hasText("Good ", substring = true))
    assert(action.getUnclippedBoundsInRoot().bottom <= greeting.getUnclippedBoundsInRoot().top)
    action.performClick()
    assertEquals(1, clicks)
  }

  private fun setContent(
    showSignInToSync: Boolean = false,
    showDiscover: Boolean = false,
    selection: SelectionViewState? = null,
  ) {
    compose.setContent {
      VoiceTheme {
        BookOverview(
          viewState =
            BookOverviewViewState.Loading.copy(
              isLoading = false,
              showSignInToSync = showSignInToSync,
              showDiscover = showDiscover,
              selection = selection,
            ),
          onSettingsClick = {},
          onSearchClick = {},
          onBookClick = {},
          onBookLongClick = {},
          onSeriesClick = {},
          onSeriesLongClick = {},
          onAuthorClick = {},
          onAuthorLongClick = {},
          onPlayButtonClick = {},
          onPermissionBugCardClick = {},
          onSignInToSync = { clicks++ },
          onListeningClick = {},
          onSurveyClick = {},
          onSurveyDismiss = {},
          onSupportCardClick = {},
          onSupportCardDismiss = {},
          onShowFoldersClick = {},
          onChooseFolderClick = {},
          onFindFreeBooksClick = {},
          onDiscoverClick = { clicks++ },
          onShowHiddenBooksChange = {},
          onGroupingChange = {},
          onShowNotDownloadedBooksChange = {},
          onSourceChange = { _, _ -> },
          onSelectAll = {},
          onSelectionClose = {},
          onSelectionEdit = {},
          onSelectionHide = {},
          onSelectionShow = {},
          onSelectionToggle = {},
        )
      }
    }
  }
}
