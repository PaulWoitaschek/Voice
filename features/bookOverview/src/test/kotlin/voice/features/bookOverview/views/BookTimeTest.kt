package voice.features.bookOverview.views

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.time.Duration.Companion.hours
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.ui.VoiceTheme
import voice.features.bookOverview.book
import voice.features.bookOverview.chapter
import voice.features.bookOverview.overview.toItemViewState

@RunWith(AndroidJUnit4::class)
class BookTimeTest {

  @get:Rule val compose = createComposeRule()

  private val chapters = listOf(chapter(duration = 8.hours.inWholeMilliseconds))

  @Test
  fun `the list shows the duration of a book at the start`() {
    val book = book(chapters, time = 0).toItemViewState()
    compose.setContent { VoiceTheme { ListBookRow(book, {}, {}) } }

    compose.onNodeWithText("8:00:00").assertExists()
  }

  @Test
  fun `the list shows the time left after one hour`() {
    val book = book(chapters, time = 1.hours.inWholeMilliseconds).toItemViewState()
    compose.setContent { VoiceTheme { ListBookRow(book, {}, {}) } }

    compose.onNodeWithText("7:00:00 left").assertExists()
  }

  @Test
  fun `up next shows the duration of a book at the start`() {
    val book = book(chapters, time = 0).toItemViewState()
    compose.setContent {
      VoiceTheme {
        ContinueListeningCard(book, upNext = true, playing = false, {}, {}, {})
      }
    }

    compose.onNodeWithText("8:00:00").assertExists()
  }
}
