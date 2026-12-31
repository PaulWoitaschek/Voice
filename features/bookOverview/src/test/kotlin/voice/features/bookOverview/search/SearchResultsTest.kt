package voice.features.bookOverview.search

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.ui.VoiceTheme
import voice.features.bookOverview.overview.BookTime

@RunWith(AndroidJUnit4::class)
class SearchResultsTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `feeds with the same name open separately when there are no matching books`() {
    val listener = mockk<BookSearchListener>(relaxUnitFun = true)
    compose.setContent {
      VoiceTheme {
        SearchResults(
          viewState =
            BookSearchViewState.Results(
              topResult = null,
              topResultPlaying = false,
              groups = emptyList(),
              sources =
                listOf(
                  SearchSourceViewState("one", "Stories"),
                  SearchSourceViewState("two", "Stories"),
                ),
              otherResults = emptyList(),
            ),
          contentPadding = PaddingValues(),
          listener = listener,
        )
      }
    }

    compose.onAllNodesWithText("RSS feed")[1].assertIsDisplayed()
    compose.onAllNodesWithText("Stories")[1].performClick()
    verify { listener.onSourceClick("two") }
  }

  @Test
  fun `the top search result shows the duration of a book at the start`() {
    compose.setContent {
      VoiceTheme {
        SearchResults(
          viewState =
            BookSearchViewState.Results(
              topResult = result("Dune"),
              topResultPlaying = false,
              groups = emptyList(),
              sources = emptyList(),
              otherResults = emptyList(),
            ),
          contentPadding = PaddingValues(),
          listener = BookSearchListener.Noop,
        )
      }
    }

    compose.onNodeWithText("1:00:00").assertIsDisplayed()
  }

  @Test
  fun `author series and feed rows appear between the first result and the other books`() {
    compose.setContent {
      VoiceTheme {
        SearchResults(
          viewState =
            BookSearchViewState.Results(
              topResult = result("Dune"),
              topResultPlaying = false,
              groups =
                listOf(
                  group(SearchGroupViewState.Kind.Author, "Frank Herbert", bookCount = 7),
                  group(SearchGroupViewState.Kind.Series, "The Expanse", bookCount = 4),
                ),
              sources = listOf(SearchSourceViewState("one", "Stories")),
              otherResults = listOf(result("Children of Dune")),
            ),
          contentPadding = PaddingValues(),
          listener = BookSearchListener.Noop,
        )
      }
    }

    compose.onNodeWithText("Author · 7 books").assertIsDisplayed()
    compose.onNodeWithText("Series · 4 books").assertIsDisplayed()
    compose.onNodeWithText("RSS feed").assertIsDisplayed()
    val tops =
      listOf("Dune", "Frank Herbert", "The Expanse", "Stories", "Children of Dune").map {
        compose.onNodeWithText(it).getBoundsInRoot().top
      }
    assertEquals(expected = tops.sorted(), actual = tops)
  }

  private fun result(title: String) =
    SearchResultViewState(
      id = BookId(title),
      title = HighlightedText(title),
      author = null,
      cover = null,
      category = BookCategory.NOT_STARTED,
      progress = 0F,
      time = BookTime.Duration("1:00:00"),
      matchTag = null,
    )

  private fun group(
    kind: SearchGroupViewState.Kind,
    name: String,
    bookCount: Int,
  ) =
    SearchGroupViewState(
      kind = kind,
      key = name,
      name = name,
      bookCount = bookCount,
      covers = listOf(null, null),
    )
}
