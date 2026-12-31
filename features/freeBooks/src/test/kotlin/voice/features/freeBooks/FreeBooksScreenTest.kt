package voice.features.freeBooks

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.freebooks.FreeBookLanguage
import voice.core.freebooks.RssSource
import voice.core.freebooks.SeriesPick
import voice.core.freebooks.SeriesSection
import voice.core.ui.VoiceTheme
import voice.navigation.Destination.FreeBooks.Entry

@RunWith(AndroidJUnit4::class)
class FreeBooksScreenTest {

  @get:Rule val compose = createComposeRule()

  private val wolf =
    FreeBookViewState(
      identifier = "wolf-359",
      title = "Wolf 359",
      author = "Kinda Evil Genius Productions",
      cover = "",
      inLibrary = false,
    )
  private val blackout =
    FreeBookViewState(
      identifier = "blackout",
      title = "Blackout",
      author = "QCODE & Endeavor Content",
      cover = "",
      inLibrary = true,
    )
  private val series = FreeBooksContent.Books(listOf(wolf, blackout), emptyMap())

  @Test
  fun `the standalone catalog keeps its title while the test group loads`() {
    setContent(null)

    compose.onNodeWithText("Free audio series").assertExists()
    compose.onNodeWithText("Discover").assertDoesNotExist()
    compose.onNodeWithText("Add RSS feed").assertDoesNotExist()
  }

  @Test
  fun `the first visit offers RSS and the catalog without an empty sources heading`() {
    var opened = false
    setContent(series, sources = emptyList(), onFeedClick = { opened = it == null })

    compose.onNodeWithText("Discover").assertExists()
    compose.onNodeWithContentDescription("Back").assertExists()
    compose.onNodeWithText("Library").assertDoesNotExist()
    compose.onNodeWithText("Your sources").assertDoesNotExist()
    compose.onNodeWithText("Free audio series").assertExists()
    compose.onNodeWithText("Search title or creator").assertExists()
    compose.onNodeWithText("Add RSS feed").performClick()
    assertEquals(true, opened)
  }

  @Test
  fun `the Discover tab opens the same catalog and returns to the library only once`() {
    var backs = 0
    setContent(series, sources = emptyList(), entry = Entry.Tab, onBack = { backs++ })

    val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    compose.onNodeWithContentDescription("Back").assertDoesNotExist()
    compose.onNodeWithText("Add RSS feed").assertExists()
    compose.onNodeWithText("Free audio series").assertExists()
    compose.onNode(tab and hasText("Discover")).assertIsSelected().performClick()
    assertEquals(0, backs)
    compose.onNode(tab and hasText("Library")).performClick()
    assertEquals(1, backs)
  }

  @Test
  fun `the language selector leaves the full row for catalog search below the feed action`() {
    setContent(series, sources = emptyList())

    val add = compose.onNodeWithText("Add RSS feed").getUnclippedBoundsInRoot()
    val language = compose.onNodeWithText("English").getUnclippedBoundsInRoot()
    val search = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
    assert(language.bottom <= search.top)
    assertEquals(add.left, search.left)
    assertEquals(add.right, search.right)
  }

  @Test
  fun `publishers distinguish saved feeds with the same title and book count`() {
    var opened: String? = null
    setContent(
      series,
      sources =
        listOf(RssSource("first", "Radio", "ARD", 2), RssSource("second", "Radio", "WDR", 2)),
      onFeedClick = { opened = it },
    )

    compose.onNodeWithText("ARD · 2 books").assertExists()
    compose.onNodeWithText("WDR · 2 books").performClick()
    assertEquals("second", opened)
  }

  @Test
  fun `saved feeds stay accessible when the catalog fails`() {
    var opened: String? = null
    setContent(
      FreeBooksContent.Error,
      sources = listOf(RssSource("abc", "Radio", null, 2)),
      onFeedClick = { opened = it },
    )

    compose
      .onNodeWithText("Your sources")
      .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    compose.onNodeWithText("2 books").assertExists()
    compose.onNodeWithText("Radio").performClick()
    assertEquals("abc", opened)
    compose.onNodeWithText("Add RSS feed").assertExists()
    compose
      .onNodeWithText("Free audio series")
      .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
  }

  @Test
  fun `without recommendations the catalog goes straight to the covers`() {
    setContent(series)

    compose.onNodeWithText("Free audio series").assertExists()
    compose.onNodeWithText("Tonight").assertDoesNotExist()
    compose.onNodeWithText("All audio series").assertDoesNotExist()
    compose.onNodeWithText("Search title or creator").assertExists()
    compose.onNodeWithText("Wolf 359").assertExists()
    compose.onNodeWithText("Kinda Evil Genius Productions").assertExists()
  }

  @Test
  fun `tonight gives a length and both the main pick and the alternative open the preview`() {
    val main = SeriesPick(SeriesSection.Tonight, 1, 118.minutes, 1, "Thriller", "Lost in space")
    val other = main.copy(position = 2, pitch = "Something shorter", duration = 70.minutes)
    val picks = listOf(Recommendation(wolf, main), Recommendation(blackout, other))
    val opened = mutableListOf<String>()
    setContent(
      series.copy(picks = mapOf(SeriesSection.Tonight to picks)),
      onBookClick = { opened += it },
    )

    compose.onNodeWithText("Tonight").assertIsSelected()
    compose.onNodeWithText("1 episode · 1 hr, 58 min").assertExists()
    compose.onNodeWithText("Lost in space").performClick()
    compose
      .onNodeWithText("Something shorter")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "In your library"))
      .performScrollTo()
      .performClick()
    assertEquals(listOf("wolf-359", "blackout"), opened)
    val grid = compose.onNode(hasScrollToIndexAction())
    grid.performScrollToNode(hasText("All audio series"))
    compose
      .onNodeWithText("All audio series")
      .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    grid.performScrollToNode(hasText("QCODE & Endeavor Content"))
  }

  @Test
  fun `choosing nonfiction replaces the picks and keeps the RSS action`() {
    setContent(series.copy(picks = recommendations()), sources = emptyList())

    compose.onNodeWithText("Nonfiction").performClick().assertIsSelected()
    compose.onNodeWithText("A true story").assertExists()
    compose.onNodeWithText("Lost in space").assertDoesNotExist()
    compose.onNodeWithText("Add RSS feed").assertExists()
  }

  @Test
  fun `clearing search in the standalone catalog shows the selected picks above the covers`() {
    val books = List(30) { wolf.copy(identifier = "book-$it", title = "Story $it") }
    val catalog = FreeBooksContent.Books(books + series.books, recommendations())
    val content = mutableStateOf(catalog)
    compose.setContent {
      VoiceTheme {
        FreeBooksContent(
          content = content.value,
          bottomBarHeight = 0.dp,
          sources = null,
          onFeedClick = {},
          catalogHeader = {},
          onBookClick = {},
          onRetry = {},
        )
      }
    }

    compose.onNodeWithText("Nonfiction").performClick()
    content.value = FreeBooksContent.Books(listOf(books[12]), emptyMap())
    compose.onNodeWithText("Story 12").assertIsDisplayed()
    content.value = catalog
    compose.onNodeWithText("Nonfiction").assertIsDisplayed().assertIsSelected()
    compose.onNodeWithText("A true story").assertIsDisplayed()
  }

  private fun recommendations(): Map<SeriesSection, List<Recommendation>> {
    val tonight = SeriesPick(SeriesSection.Tonight, 1, 2.hours, 1, "Thriller", "Lost in space")
    val facts = tonight.copy(section = SeriesSection.Nonfiction, pitch = "A true story")
    return mapOf(
      SeriesSection.Tonight to listOf(Recommendation(wolf, tonight)),
      SeriesSection.Nonfiction to listOf(Recommendation(blackout, facts)),
    )
  }

  @Test
  fun `the shelf shows the selected language`() {
    setContent(series, language = FreeBookLanguage.German)

    compose.onNodeWithText("German").assertExists()
  }

  @Test
  fun `a search without results shows the search text`() {
    setContent(FreeBooksContent.Empty("qwertz"))

    compose.onNodeWithText("No audio series found for “qwertz”.").assertExists()
  }

  @Test
  fun `the sheet shows the title, creator, episode count, length, description and add to library`() {
    var added = 0
    setSheet(
      wolf,
      duration = 38.hours,
      chapterCount = 61,
      description = "Life aboard a space station.",
      onAdd = { added++ },
    )

    compose.onNodeWithText("Wolf 359").assertExists()
    compose.onNodeWithText("Kinda Evil Genius Productions").assertExists()
    compose.onNodeWithText("61 episodes · 38 hr").assertExists()
    compose.onNodeWithText("Life aboard a space station.").assertExists()
    compose.onNodeWithText("Add to library").assertIsEnabled().performClick()

    assertEquals(expected = 1, actual = added)
  }

  @Test
  fun `the sheet, a feed with the mark explicit, explicit is next to the number of episodes`() {
    setSheet(wolf, duration = 38.hours, chapterCount = 61, explicit = true)

    compose.onNodeWithText("61 episodes · Explicit · 38 hr").assertExists()
  }

  @Test
  fun `the sheet, a feed without the mark, no explicit`() {
    setSheet(wolf, duration = 38.hours, chapterCount = 61)

    compose.onNodeWithText("Explicit", substring = true).assertDoesNotExist()
  }

  @Test
  fun `the sheet of a series, under the button, a free podcast and episodes may contain ads`() {
    setSheet(wolf)

    compose.onNodeWithText("A free podcast. Episodes may contain ads.").assertExists()
  }

  @Test
  fun `the sheet of a series, the cover has a play button that plays a sample`() {
    var sampled = 0
    setSheet(wolf, onSampleClick = { sampled++ })

    compose.onNodeWithContentDescription("Play a sample").performClick()

    assertEquals(expected = 1, actual = sampled)
  }

  @Test
  fun `a series with one episode has one episode`() {
    setSheet(wolf, duration = Duration.ZERO, chapterCount = 1)

    compose.onNodeWithText("1 episode").assertExists()
  }

  @Test
  fun `the language sheet offers English and German`() {
    var selected: FreeBookLanguage? = null
    setContent(series, onLanguageSelect = { selected = it })

    compose.onNodeWithContentDescription("Series language, English").performClick()
    compose
      .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
      .assertCountEquals(2)
    compose.onNodeWithText("German").performClick()

    assertEquals(expected = FreeBookLanguage.German, actual = selected)
  }

  @Test
  fun `a language has its name in the language of the app`() {
    assertEquals(
      expected = "Deutsch",
      actual = FreeBookLanguage.German.displayName(Locale.GERMAN),
    )
    assertEquals(
      expected = "Anglais",
      actual = FreeBookLanguage.English.displayName(Locale.FRENCH),
    )
  }

  @Test
  fun `a shelf error offers to try again`() {
    var retries = 0
    setContent(FreeBooksContent.Error, onRetry = { retries++ })

    compose.onNodeWithText("Something went wrong 😢").assertExists()
    compose.onNodeWithText("Try again").performScrollTo().performClick()

    assertEquals(expected = 1, actual = retries)
  }

  @Test
  fun `a series in the library has a check mark on the cover`() {
    setContent(series)

    compose
      .onNodeWithText("Blackout")
      .assert(
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "In your library"),
      )
    compose
      .onNodeWithText("Wolf 359")
      .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
  }

  @Test
  fun `the sheet, a sample plays, the button on the cover stops it`() {
    setSheet(wolf, sample = SampleState.Playing)

    compose.onNodeWithContentDescription("Stop the sample").assertExists()
  }

  @Test
  fun `the sheet of a series in the library can't add it again`() {
    setSheet(blackout)

    compose.onNodeWithText("In your library").assertIsNotEnabled()
  }

  @Test
  fun `a length has hours and minutes`() {
    assertEquals(expected = "11 hr, 4 min", actual = lengthText(11.hours + 4.minutes, Locale.US))
    assertEquals(expected = "45 min", actual = lengthText(45.minutes, Locale.US))
  }

  private fun setContent(
    content: FreeBooksContent?,
    language: FreeBookLanguage = FreeBookLanguage.English,
    sources: List<RssSource>? = null,
    entry: Entry = if (sources == null) Entry.Catalog else Entry.Settings,
    onBack: () -> Unit = {},
    onFeedClick: (String?) -> Unit = {},
    onLanguageSelect: (FreeBookLanguage) -> Unit = {},
    onBookClick: (String) -> Unit = {},
    onRetry: () -> Unit = {},
  ) {
    compose.setContent {
      VoiceTheme {
        FreeBooks(
          entry = entry,
          viewState =
            FreeBooksViewState(
              language = language,
              content = content,
              sheet = null,
              sources = sources,
            ),
          onFeedClick = onFeedClick,
          query = TextFieldState(),
          onBack = onBack,
          onLanguageSelect = onLanguageSelect,
          onBookClick = onBookClick,
          onRetry = onRetry,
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
    description: String? = null,
    explicit: Boolean = false,
    chapterCount: Int = 12,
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
                  chapterCount = chapterCount,
                  duration = duration,
                  description = description,
                  sample = sample,
                  explicit = explicit,
                ),
            ),
          onAdd = onAdd,
          onSampleClick = onSampleClick,
          onRetry = {},
        )
      }
    }
  }
}
