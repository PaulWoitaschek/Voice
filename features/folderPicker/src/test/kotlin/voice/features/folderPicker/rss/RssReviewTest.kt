package voice.features.folderPicker.rss

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import voice.core.data.BookId
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.RssCatalog
import voice.core.freebooks.RssChoice
import voice.core.freebooks.RssFeed
import voice.core.freebooks.RssFollow
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class RssReviewTest {

  @get:Rule val compose = createComposeRule()

  private val save = mockk<(RssChoice) -> Unit>(relaxed = true)
  private val open = mockk<(BookId) -> Unit>(relaxed = true)
  private val series = "Mia Meilenstein"
  private val season = RssFollow(series, 2)
  private val first = episode(1, "$series (S01F01): Mias Geburtstag")
  private val second =
    listOf(
      episode(2, "$series (S02F01): Wo ist Mias Mutter?"),
      episode(3, "$series (S02F02): Die Suche"),
    )
  private val trolle =
    listOf(
      episode(4, "Trolle nach Island (1/2): Reise"),
      episode(5, "Trolle nach Island (2/2): Der Drache erwacht"),
    )
  private val catalog =
    RssCatalog(
      RssFeed(
        "https://example.org",
        "Maus",
        "WDR",
        null,
        listOf(first) + second + trolle,
        serial = false,
      ),
    )
  private val book = BookId("book")
  private val saved =
    catalog.copy(
      sourceId = "source",
      books = mapOf(book to "My book"),
      owners = second.associate { it.url to book },
      follows = setOf(season),
      seasons = mapOf(season to book),
    )

  @Test
  fun `back from story details returns to the same position in the catalog`() {
    show(longCatalog())
    compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Story 25"))
    val story = compose.onNodeWithText("Story 25")
    val top = story.fetchSemanticsNode().boundsInRoot.top
    story.performClick()
    compose.onNodeWithText("Add 1 book").assertIsDisplayed()

    compose.onNodeWithContentDescription("Back").performClick()

    val restored = compose.onNodeWithText("Story 25").assertIsDisplayed()
    assertEquals(top, restored.fetchSemanticsNode().boundsInRoot.top)
  }

  @Test
  fun `back from a book preview keeps the episode selection and scroll position`() {
    show(longCatalog())
    tap("Choose episodes")
    compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Story 25"))
    val episode = compose.onNodeWithText("Story 25")
    episode.performClick()
    val top = episode.fetchSemanticsNode().boundsInRoot.top
    tap("Create book")
    compose.onNodeWithText("Add 1 book").assertIsDisplayed()

    compose.onNodeWithContentDescription("Back").performClick()

    val restored = compose.onNodeWithText("Story 25").assertIsOn()
    assertEquals(top, restored.fetchSemanticsNode().boundsInRoot.top)
  }

  @Test
  fun `back from choosing episodes keeps the season and its follow setting`() {
    show()
    tap(series)
    tap("Season 2")
    tap("Include new episodes in this season")
    tap("Choose episodes")
    compose.onNodeWithText("Create book").assertIsDisplayed()

    compose.onNodeWithContentDescription("Back").performClick()

    compose.onNodeWithText("Include new episodes in this season").assertIsOff()
    tap("Add 1 book")
    verify { save(RssChoice(second, scope = season, follow = false)) }
  }

  @Test
  fun `saving a season returns to the same position in the saved feed`() {
    val stories = List(25) { episode(100 + it, "Show $it (S01F01): Pilot") }
    val feed = RssFeed("https://example.org", "Maus", "WDR", null, stories + second, serial = false)
    val source = mutableStateOf(saved.copy(feed = feed))
    compose.setContent {
      VoiceTheme {
        RssReview(source.value, false, {}, {}, open, save, null, onReplace = {})
      }
    }
    compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(series))
    val top = compose.onNodeWithText(series).fetchSemanticsNode().boundsInRoot.top
    tap(series)
    tap("Season 2")
    tap("Include new episodes in this season")
    tap("Save")
    verify { save(RssChoice(second, scope = season, follow = false)) }

    compose.runOnIdle { source.value = source.value.copy(follows = emptySet()) }

    val restored = compose.onNodeWithText(series).assertIsDisplayed()
    assertEquals(top, restored.fetchSemanticsNode().boundsInRoot.top)
  }

  @Test
  fun `two taps during the transition open the story only once`() {
    show()
    val story = compose.onNode(hasText(series) and hasClickAction())
    compose.mainClock.autoAdvance = false
    story.performClick()
    compose.mainClock.advanceTimeBy(32)
    story.performTouchInput { click(centerLeft.copy(x = 12f)) }
    compose.mainClock.autoAdvance = true
    compose.onNodeWithText("Entire series").assertIsDisplayed()

    compose.onNodeWithContentDescription("Back").performClick()

    compose.onNodeWithText("Trolle nach Island").assertIsDisplayed()
  }

  @Test
  fun `a tap on the outgoing preview after back cannot add a book`() {
    show()
    tap("Trolle nach Island")
    compose.onNodeWithText("Add 1 book").assertIsDisplayed()
    compose.mainClock.autoAdvance = false
    compose.onNodeWithContentDescription("Back").performClick()
    compose.mainClock.advanceTimeBy(32)
    compose.onNodeWithText("Add 1 book").performTouchInput {
      click(centerRight.copy(x = width - 12f))
    }
    compose.mainClock.autoAdvance = true

    compose.onNodeWithText("Trolle nach Island").assertIsDisplayed()
    verify(exactly = 0) { save(any()) }
  }

  @Test
  fun `search finds the story by a chapter name and adds only that story`() {
    show()
    type("drache")
    compose.onNodeWithText(series).assertDoesNotExist()
    tap("Trolle nach Island")
    compose.onNodeWithText("2 chapters · 40 min").assertExists()
    trolle.forEach { compose.onNodeWithText(it.name).assertExists() }
    tap("Add 1 book")
    verify { save(RssChoice(trolle)) }
  }

  @Test
  fun `entire series creates two books and includes future seasons`() {
    show()
    tap(series)
    tap("Entire series")
    compose.onNodeWithText("Include new episodes and seasons").assertIsOn()
    compose.onNodeWithText("Only when you refresh the feed.").assertExists()
    tap("Add 2 books")
    verify { save(RssChoice(listOf(first) + second, scope = RssFollow(series), follow = true)) }
  }

  @Test
  fun `season two adds one book and follows only that season`() {
    show()
    tap(series)
    tap("Season 2")
    compose.onNodeWithText("Include new episodes in this season").assertIsOn()
    tap("Add 1 book")
    verify { save(RssChoice(second, scope = season, follow = true)) }
  }

  @Test
  fun `all episodes of one season lead to the same preview after deselecting and selecting again`() {
    show()
    tap("Choose episodes")
    second.forEach { tap(it.name) }
    tap(second.first().name)
    tap(second.first().name)
    tap("Create book")
    compose.onNodeWithText("Include new episodes in this season").assertIsOn()
    tap("Add 1 book")
    verify { save(RssChoice(second, scope = season, follow = true)) }
  }

  @Test
  fun `selecting across searches keeps the chosen order and allows a custom title`() {
    show()
    tap("Choose episodes")
    type("Drache")
    tap(trolle.last().name)
    type("Geburtstag")
    tap(first.name)
    compose.onNodeWithText("Entire series").assertDoesNotExist()
    tap("Create book")
    type("Two stories")
    tap("Add 1 book")
    verify { save(RssChoice(listOf(trolle.last(), first), title = "Two stories")) }
  }

  @Test
  fun `two versions show publication date and duration down to the second`() {
    val first =
      episode(4, "Reise").copy(duration = 20.minutes + 4.seconds, published = "2026-11-29")
    val other = first.copy(url = "https://example.org/5", duration = 20.minutes + 8.seconds)
    show(
      RssCatalog(
        RssFeed("https://example.org", "Radio", null, null, listOf(first, other), serial = false),
      ),
    )
    compose.onNodeWithText("2026-11-29 · 20:04").assertExists()
    compose.onNodeWithText("2026-11-29 · 20:08").assertExists()
  }

  @Test
  @Config(qualifiers = "w891dp-h411dp-land")
  fun `a short screen scrolls the follow option and confirmation together`() {
    show(
      RssCatalog(
        RssFeed("https://example.org", series, "WDR", null, listOf(first) + second, serial = false),
      ),
    )
    compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Add 2 books"))
    compose.onNodeWithText("Include new episodes and seasons").assertIsDisplayed()
    compose.onNodeWithText("Add 2 books").assertIsDisplayed()
  }

  @Test
  fun `a partly assigned custom selection still needs a new season book`() {
    show(
      saved.copy(
        owners = mapOf(second.first().url to book),
        seasons = emptyMap(),
        follows = emptySet(),
      ),
    )
    tap(series)
    compose.onNodeWithText("Add 2 books").assertExists()
    tap("Season 2")
    tap("Add 1 book")
    verify { save(RssChoice(second, scope = season, follow = false)) }
  }

  @Test
  fun `a hidden fixed season with new episodes can open without adding them`() {
    show(
      saved.copy(
        owners = mapOf(second.first().url to book),
        follows = emptySet(),
        hidden = setOf(book),
      ),
    )
    tap(series)
    tap("Season 2")
    compose.onNodeWithText("Save").assertExists()
    tap("Show and open")
    verify { open(book) }
    verify(exactly = 0) { save(any()) }
  }

  @Test
  fun `a season already in a custom book cannot start following`() {
    show(saved.copy(seasons = emptyMap(), follows = emptySet()))
    tap(series)
    tap("Season 2")
    compose.onNodeWithText("Include new episodes in this season").assertDoesNotExist()
    tap("Open book")
    verify { open(book) }
  }

  @Test
  fun `a season covered by the entire series keeps its inherited setting`() {
    show(saved.copy(follows = setOf(RssFollow(series))))
    tap(series)
    tap("Season 2")
    compose.onNodeWithText("Include new episodes in this season").assertIsOn().assertIsNotEnabled()
    tap("Open book")
    verify { open(book) }
  }

  @Test
  fun `an existing season can stop following without adding chapters`() {
    show(saved)
    tap(series)
    tap("Season 2")
    tap("Include new episodes in this season")
    tap("Save")
    verify { save(RssChoice(second, scope = season, follow = false)) }
  }

  @Test
  fun `show and open restores an existing hidden book without adding it again`() {
    show(saved.copy(hidden = setOf(book)))
    tap(series)
    tap("Season 2")
    tap("Show and open")
    verify { open(book) }
    verify(exactly = 0) { save(any()) }
  }

  @Test
  fun `only unassigned episodes can be appended and the preview shows the chosen book`() {
    show(saved)
    tap("Choose episodes")
    compose.onNodeWithText(second.first().name).assertIsNotEnabled()
    tap(first.name)
    tap("Add to existing book")
    tap("My book")
    compose.onNodeWithText("My book").assertExists()
    verify(exactly = 0) { save(any()) }
    tap("Add 1 chapter")
    verify { save(RssChoice(listOf(first), appendTo = book)) }
  }

  @Test
  fun `add chapters starts with its book selected and confirms the order`() {
    show(saved, appendTo = book)
    tap(first.name)
    tap(trolle.first().name)
    tap("Preview")
    compose.onNodeWithContentDescription("Move up").performClick()
    tap("Add 2 chapters")
    verify { save(RssChoice(listOf(trolle.first(), first), appendTo = book)) }
  }

  private fun show(source: RssCatalog = catalog, appendTo: BookId? = null) {
    compose.setContent {
      VoiceTheme {
        RssReview(source, false, {}, {}, open, save, appendTo, onReplace = {})
      }
    }
  }

  private fun longCatalog(): RssCatalog {
    val episodes = List(40) { episode(it, "Story $it") }
    return RssCatalog(RssFeed("https://example.org", "Maus", "WDR", null, episodes, serial = false))
  }

  private fun episode(index: Int, name: String) =
    FreeBookChapter("https://example.org/$index", name, 20.minutes, 0)

  private fun type(query: String) {
    compose.onNode(hasSetTextAction()).performTextReplacement(query)
  }

  private fun tap(text: String) {
    compose.onNodeWithText(text).performClick()
  }
}
