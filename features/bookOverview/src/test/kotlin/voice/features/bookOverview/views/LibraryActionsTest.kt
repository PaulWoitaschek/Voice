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
  fun `library, an audio series, the row find more free audio series opens the free audio series`() {
    setContent(showFindMoreFreeBooks = true)

    compose.onNodeWithText("Find more free audio series").performClick()

    assertEquals(expected = 1, actual = clicks)
  }

  @Test
  fun `library, no audio series, no row find more free audio series`() {
    setContent(showFindMoreFreeBooks = false)

    compose.onAllNodesWithText("Find more free audio series").assertCountEquals(0)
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
    showFindMoreFreeBooks: Boolean = false,
    showSignInToSync: Boolean = false,
  ) {
    compose.setContent {
      VoiceTheme {
        Library(
          viewState =
            BookOverviewViewState.Loading.copy(
              isLoading = false,
              showSignInToSync = showSignInToSync,
              showFindMoreFreeBooks = showFindMoreFreeBooks,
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
          onAudioSeriesClick = {},
          onFindFreeBooksClick = { clicks++ },
          onHiddenBooksClick = {},
          onSelectionToggle = {},
        )
      }
    }
  }
}
