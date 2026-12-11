package voice.features.bookOverview.editBook

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.data.BookId
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
class EditBookSheetTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `tapping a series suggestion fills the series and moves the focus to the part`() {
    var state by
      mutableStateOf(
        EditBookState(
          title = "The Light Fantastic",
          author = "Terry Pratchett",
          bookId = BookId("book"),
          cover = null,
          allSeries = listOf(NameSuggestion("Discworld", bookCount = 1)),
        ),
      )
    compose.setContent {
      VoiceTheme {
        EditBookSheet(
          viewState = state,
          onTitleChange = {},
          onAuthorChange = {},
          onSeriesChange = { state = state.copy(series = it) },
          onPartChange = {},
          onConfirm = {},
          onDismiss = {},
        )
      }
    }
    val series = compose.onNode(hasSetTextAction() and hasText("Series"))

    series.performTextInput("Di")
    compose.onNodeWithText("Discworld").performClick()

    series.assertTextContains("Discworld")
    compose.onNode(hasSetTextAction() and hasText("Part")).assertIsFocused()
  }
}
