package voice.features.freeBooks

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.freebooks.FreeBookGenre
import voice.core.freebooks.FreeBookLanguage
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
class FreeBooksScreenTest {

  @get:Rule val compose = createComposeRule()

  private val sherlock =
    FreeBookViewState(
      identifier = "adventures_holmes",
      title = "The Adventures of Sherlock Holmes",
      author = "Arthur Conan Doyle",
      cover = "",
      inLibrary = false,
    )
  private val emma =
    FreeBookViewState(
      identifier = "emma_librivox",
      title = "Emma",
      author = "Jane Austen",
      cover = "",
      inLibrary = true,
    )
  private val books = FreeBooksContent.Books(listOf(sherlock, emma), FreeBooksContent.More.None)

  @Test
  fun `the free audiobooks have their title and say where the books come from`() {
    setContent(books)

    compose.onNodeWithText("Free audiobooks").assertExists()
    compose.onNodeWithText("Classics read by volunteers, from LibriVox").assertExists()
    compose.onNodeWithText("Search title or author").assertExists()
  }

  @Test
  fun `the free audiobooks in German, the language at the top is German`() {
    setContent(books, language = FreeBookLanguage.German)

    compose.onNodeWithText("German").assertExists()
  }

  @Test
  fun `the free audiobooks, tap the language, each language is in the list`() {
    setContent(books)

    compose.onNodeWithContentDescription("Language of the books, English").performClick()

    assertEquals(expected = 13, actual = FreeBookLanguage.entries.size)
    listOf("German", "Spanish", "French", "Dutch", "Portuguese", "Italian", "Greek").forEach {
      compose.onNodeWithText(it).assertExists()
    }
  }

  @Test
  fun `a language has its name in the language of the app`() {
    assertEquals(
      expected = "Deutsch",
      actual = FreeBookLanguage.German.displayName(Locale.GERMAN),
    )
    assertEquals(
      expected = "Hebrew",
      actual = FreeBookLanguage.Hebrew.displayName(Locale.ENGLISH),
    )
  }

  @Test
  fun `the free audiobooks have a chip for each genre, a tap chooses it`() {
    var chosen: FreeBookGenre? = null
    setContent(books, onGenreSelect = { chosen = it })

    listOf("Mystery", "Adventure", "Romance", "Children", "Science fiction", "Horror", "Humor")
      .forEach { compose.onNodeWithText(it).assertExists() }
    compose.onNodeWithText("Mystery").performClick()

    assertEquals(expected = FreeBookGenre.Mystery, actual = chosen)
  }

  @Test
  fun `a genre without a book, no free audiobooks found for the genre`() {
    setContent(FreeBooksContent.Empty(search = "", genre = FreeBookGenre.Horror))

    compose.onNodeWithText("No free audiobooks found for “Horror”.").assertExists()
  }

  @Test
  fun `the sheet shows the stars and what the book is about`() {
    setSheet(sherlock, rating = 4.8, description = "Twelve stories.")

    compose.onNodeWithText("12 chapters · 11 hr · ★ 4.8").assertExists()
    compose.onNodeWithText("Twelve stories.").assertExists()
  }

  @Test
  fun `the free audiobooks, a search finds nothing, no free audiobooks found for the search`() {
    setContent(FreeBooksContent.Empty("qwertz"))

    compose.onNodeWithText("No free audiobooks found for “qwertz”.").assertExists()
  }

  @Test
  fun `the free audiobooks, offline, the message and try again`() {
    var retries = 0
    setContent(FreeBooksContent.Error, onRetry = { retries++ })

    compose
      .onNodeWithText("Couldn't load the free audiobooks. Check your connection and try again.")
      .assertExists()
    compose.onNodeWithText("Try again").performClick()

    assertEquals(expected = 1, actual = retries)
  }

  @Test
  fun `the free audiobooks, a book is in the library, its cover has a check mark`() {
    setContent(books)

    compose
      .onNodeWithText("Emma")
      .assert(
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "In your library"),
      )
    compose
      .onNodeWithText("The Adventures of Sherlock Holmes")
      .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
  }

  @Test
  fun `the sheet has title, author, chapters, length and add to library`() {
    var added = 0
    setSheet(sherlock, onAdd = { added++ })

    compose.onNodeWithText("The Adventures of Sherlock Holmes").assertExists()
    compose.onNodeWithText("Arthur Conan Doyle").assertExists()
    compose.onNodeWithText("12 chapters · 11 hr").assertExists()
    compose.onNodeWithText("Free and in the public domain.").assertExists()
    compose.onNodeWithText("Add to library").assertIsEnabled().performClick()

    assertEquals(expected = 1, actual = added)
  }

  @Test
  fun `the sheet, the cover has a play button that plays a sample`() {
    var sampled = 0
    setSheet(sherlock, onSampleClick = { sampled++ })

    compose.onNodeWithContentDescription("Play a sample").performClick()

    assertEquals(expected = 1, actual = sampled)
  }

  @Test
  fun `the sheet, a sample plays, the button on the cover stops it`() {
    setSheet(sherlock, sample = SampleState.Playing)

    compose.onNodeWithContentDescription("Stop the sample").assertExists()
  }

  @Test
  fun `the sheet of a book that is in the library can't add it again`() {
    setSheet(emma)

    compose.onNodeWithText("In your library").assertIsNotEnabled()
  }

  @Test
  fun `a book without a length shows only its chapters`() {
    setSheet(sherlock, duration = Duration.ZERO)

    compose.onNodeWithText("12 chapters").assertExists()
  }

  @Test
  fun `a length has hours and minutes`() {
    assertEquals(expected = "11 hr, 4 min", actual = lengthText(11.hours + 4.minutes, Locale.US))
    assertEquals(expected = "45 min", actual = lengthText(45.minutes, Locale.US))
  }

  private fun setContent(
    content: FreeBooksContent,
    language: FreeBookLanguage = FreeBookLanguage.English,
    onRetry: () -> Unit = {},
    onGenreSelect: (FreeBookGenre?) -> Unit = {},
  ) {
    compose.setContent {
      VoiceTheme {
        FreeBooks(
          viewState = FreeBooksViewState(language = language, content = content, sheet = null),
          query = TextFieldState(),
          onBack = {},
          onLanguageSelect = {},
          onGenreSelect = onGenreSelect,
          onBookClick = {},
          onRetry = onRetry,
          onLoadMore = {},
          onDetailRetry = {},
          onAdd = {},
          onSampleClick = {},
          onSheetDismiss = {},
        )
      }
    }
  }

  private fun setSheet(
    book: FreeBookViewState,
    duration: Duration = 11.hours,
    sample: SampleState = SampleState.Stopped,
    rating: Double? = null,
    description: String? = null,
    onAdd: () -> Unit = {},
    onSampleClick: () -> Unit = {},
  ) {
    compose.setContent {
      VoiceTheme {
        FreeBookSheetContent(
          viewState =
            FreeBookSheetViewState(
              book = book,
              detail =
                FreeBookSheetViewState.Detail.Loaded(
                  chapterCount = 12,
                  duration = duration,
                  description = description,
                  sample = sample,
                ),
              rating = rating,
            ),
          onAdd = onAdd,
          onSampleClick = onSampleClick,
          onRetry = {},
        )
      }
    }
  }
}
