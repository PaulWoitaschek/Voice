package voice.features.bookOverview.views

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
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
import voice.features.bookOverview.overview.BookOverviewViewState

@RunWith(AndroidJUnit4::class)
class LibraryActionsTest {

  @get:Rule val compose = createComposeRule()

  private var clicks = 0

  @Test
  fun `the test group opens audio series from the greeting`() {
    setContent(showAudioSeries = true)

    compose.onNodeWithText("Audio series").performClick()

    assertEquals(expected = 1, actual = clicks)
  }

  @Test
  fun `the control group has no audio series button`() {
    setContent(showAudioSeries = false)

    compose.onAllNodesWithText("Audio series").assertCountEquals(0)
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
    showAudioSeries: Boolean = false,
    showSignInToSync: Boolean = false,
  ) {
    compose.setContent {
      VoiceTheme {
        Library(
          viewState =
            BookOverviewViewState.Loading.copy(
              isLoading = false,
              showSignInToSync = showSignInToSync,
              showAudioSeries = showAudioSeries,
            ),
          gridState = rememberLazyGridState(),
          onBookClick = {},
          onBookLongClick = {},
          onSeriesClick = {},
          onSeriesLongClick = {},
          onAuthorClick = {},
          onAuthorLongClick = {},
          onPlayClick = {},
          onPermissionBugCardClick = {},
          onSignInToSync = { clicks++ },
          onListeningClick = {},
          onSurveyClick = {},
          onSurveyDismiss = {},
          onSupportCardClick = {},
          onSupportCardDismiss = {},
          onShowFoldersClick = {},
          onChooseFolderClick = {},
          onAudioSeriesClick = { clicks++ },
          onFindFreeBooksClick = {},
          onHiddenBooksClick = {},
          onSelectionToggle = {},
        )
      }
    }
  }
}
