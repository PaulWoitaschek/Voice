package voice.features.bookOverview.views

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
class EmptyLibraryStartTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `library, no books and no folders, the start has find free audio series and choose a folder`() {
    val clicks = mutableListOf<String>()
    compose.setContent {
      VoiceTheme {
        EmptyLibraryStart(
          onFindFreeBooksClick = { clicks += "audio series" },
          onChooseFolderClick = { clicks += "folder" },
        )
      }
    }

    compose
      .onNodeWithText("Start with a free audio series, or choose the folder with your audiobooks.")
      .assertExists()
    compose.onNodeWithText("Find free audio series").performClick()
    compose.onNodeWithText("Choose a folder").performClick()

    assertEquals(expected = listOf("audio series", "folder"), actual = clicks)
  }
}
