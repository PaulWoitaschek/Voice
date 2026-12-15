package voice.features.bookOverview.views

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.test.assertCountEquals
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
class LibraryFindMoreFreeBooksTest {

  @get:Rule val compose = createComposeRule()

  private var clicks = 0

  @Test
  fun `library, a free book, the row find more free audiobooks opens the free audiobooks`() {
    setContent(showFindMoreFreeBooks = true)

    compose.onNodeWithText("Find more free audiobooks").performClick()

    assertEquals(expected = 1, actual = clicks)
  }

  @Test
  fun `library, no free book, no row find more free audiobooks`() {
    setContent(showFindMoreFreeBooks = false)

    compose.onAllNodesWithText("Find more free audiobooks").assertCountEquals(0)
  }

  private fun setContent(showFindMoreFreeBooks: Boolean) {
    compose.setContent {
      VoiceTheme {
        Library(
          viewState =
            BookOverviewViewState.Loading.copy(
              isLoading = false,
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
          onListeningClick = {},
          onSurveyClick = {},
          onSurveyDismiss = {},
          onSupportCardClick = {},
          onSupportCardDismiss = {},
          onShowFoldersClick = {},
          onChooseFolderClick = {},
          onFindFreeBooksClick = { clicks++ },
          onHiddenBooksClick = {},
          onSelectionToggle = {},
        )
      }
    }
  }
}
