package voice.features.folderPicker.rss

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.RssFeed
import voice.core.freebooks.RssLibrary
import voice.core.freebooks.RssPreview
import voice.core.ui.VoiceTheme
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class AddRssFeedTest {

  @get:Rule val compose = createComposeRule()

  private val library = mockk<RssLibrary>()
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val id = BookId("book")
  private val link = "https://example.org/stories?key=private"
  private val feed =
    RssFeed(
      link,
      "Babylon Berlin",
      "WDR",
      null,
      listOf("Der nasse Fisch" to 8, "Der stumme Tod" to 6, "Goldstein" to 4).flatMapIndexed {
        index,
        (title, count) ->
        (1..count).map { number ->
          FreeBookChapter(
            "https://example.org/$index/$number",
            "$title ($number/$count)",
            20.minutes,
            0,
            season = index + 1,
          )
        }
      },
    )

  @Test
  fun `a personal link only loads on Preview and Back keeps it editable without adding books`() {
    enterLink()
    coVerify(exactly = 0) {
      val _ = library.preview(any())
    }
    tap("Preview")

    compose.onNodeWithText("Babylon Berlin").assertExists()
    compose.onNodeWithText("WDR").assertExists()
    compose.onNodeWithText("18 episodes · 6 hr").assertExists()
    compose.onNodeWithText("Add 3 books").assertExists()
    compose.onNodeWithText("Split").assertDoesNotExist()
    compose.onNodeWithContentDescription("Back").performClick()
    compose.onNodeWithText(link).assertExists()
    coVerify(exactly = 0) {
      val _ = library.add(any(), any())
    }
  }

  @Test
  fun `Something looks wrong shows Split and Done leaves the six books in the preview until Add`() {
    enterLink()
    tap("Preview")
    tap("Something looks wrong?")
    compose.onAllNodesWithText("Split").assertCountEquals(3)
    tap("Goldstein")
    tap("Split into 4 books")
    tap("Done")

    compose.onNodeWithText("Join").assertDoesNotExist()
    coVerify(exactly = 0) {
      val _ = library.add(any(), any())
    }
    tap("Add 6 books")
    coVerify {
      val _ = library.add(feed, feed.initialLayout().toggle(3))
    }
    verify { navigator.setRoot(Destination.BookOverview) }
  }

  @Test
  fun `joining everything then splitting restores six books and Join on Goldstein restores three`() {
    enterLink()
    tap("Preview")
    tap("Something looks wrong?")
    tap("Goldstein")
    tap("Split into 4 books")
    val joinAll = "Join everything into one book"
    compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(joinAll))
    tap(joinAll)
    tap("Split")
    tap("Split into 6 books")
    tap("Join")
    tap("Join into one book")
    tap("Done")

    compose.onNodeWithText("Add 3 books").assertExists()
  }

  @Test
  fun `a single episode has no split or join action`() {
    val single = RssFeed(link, "Short story", null, null, feed.episodes.take(1))
    enterLink(result = RssPreview.Ready(single))
    tap("Preview")
    compose.onNodeWithText("Add 1 book").assertExists()
    compose.onNodeWithText("Something looks wrong?").assertDoesNotExist()
  }

  @Test
  fun `split shows the book names when the publisher omits episode titles`() {
    val unnamed =
      RssFeed(
        link,
        "Stories",
        null,
        null,
        feed.episodes.take(2).map { it.copy(name = "", season = null) },
      )
    enterLink(result = RssPreview.Ready(unnamed))
    tap("Preview")
    tap("Something looks wrong?")
    tap("Split")
    compose.onNodeWithText("Stories · 1, Stories · 2", substring = true).assertExists()
    tap("Split into 2 books")
    compose.onNodeWithText("1   Stories · 1").assertExists()
  }

  @Test
  fun `a mixed subscription shows sample titles even when its seasons have numbers`() {
    val mixed =
      RssFeed(
        link,
        "Collection",
        null,
        null,
        feed.episodes.mapIndexed { index, episode -> episode.copy(name = "Story $index") },
      )
    enterLink(result = RssPreview.Ready(mixed))
    tap("Preview")
    compose.onNodeWithText("Story 0", substring = true).assertExists()
  }

  @Test
  fun `a mixed feed shows the first titles and omits an incomplete duration`() {
    val mixed =
      RssFeed(
        link,
        "Collection",
        null,
        null,
        listOf(
          FreeBookChapter("https://example.org/1", "First show", 20.minutes, 0),
          FreeBookChapter("https://example.org/2", "Second show", Duration.ZERO, 0),
        ),
      )
    enterLink(result = RssPreview.Ready(mixed))
    tap("Preview")
    compose.onNodeWithText("2 episodes").assertExists()
    compose.onNodeWithText("First show", substring = true).assertExists()
    compose.onNodeWithText("Second show", substring = true).assertExists()
    tap("Something looks wrong?")
    tap("Split")
    tap("Split into 2 books")
    tap("Done")
    compose.onNodeWithText("Add 2 books").assertExists()
  }

  @Test
  fun `adding the first RSS feed in setup opens the usual completion screen`() {
    enterLink(origin = Origin.Onboarding)
    tap("Preview")
    tap("Add 3 books")

    verify { navigator.goTo(Destination.OnboardingCompletion) }
  }

  @Test
  fun `an existing feed link offers to open the book without adding it again`() {
    enterLink(result = RssPreview.Existing(id))
    tap("Preview")
    compose.onNodeWithText("Already in your library").assertExists()
    tap("Open book")

    verify { navigator.goTo(Destination.Playback(id)) }
    coVerify(exactly = 0) {
      val _ = library.add(any(), any())
    }
  }

  @Test
  fun `a web page leaves the link editable and an empty feed adds nothing`() {
    enterLink(result = RssPreview.InvalidLink)
    tap("Preview")
    compose.onNodeWithText("Paste the RSS feed link, not the show page.").assertExists()
    val other = "https://example.org/empty"
    coEvery { library.preview(other) } returns RssPreview.NoEpisodes
    compose.onNode(hasSetTextAction()).performTextReplacement(other)
    tap("Preview")
    compose.onNodeWithText("No playable episodes found.").assertExists()
    coVerify(exactly = 0) {
      val _ = library.add(any(), any())
    }
  }

  @Test
  fun `a provider that does not respond offers Try again`() {
    enterLink(result = RssPreview.Unavailable)
    tap("Preview")
    compose.onNodeWithText("Couldn't load the feed.").assertExists()
    coEvery { library.preview(link) } returns RssPreview.Ready(feed)
    tap("Try again")
    compose.onNodeWithText("Add 3 books").assertExists()
  }

  @Test
  fun `a failed import offers retry and keeps the link`() {
    enterLink()
    coEvery { library.add(any(), any()) } returns null
    tap("Preview")
    tap("Add 3 books")
    compose.onNodeWithText(link).assertExists()
    compose.onNodeWithText("Try again").assertExists()
    verify(exactly = 0) { navigator.setRoot(any()) }
  }

  @Test
  fun `replacing an expired link asks for confirmation without changing the books`() {
    coEvery { library.replace(id, feed) } returns true
    enterLink(replace = id)
    tap("Preview")
    compose.onNodeWithText("Babylon Berlin").assertExists()
    compose.onNodeWithText("Something looks wrong?").assertDoesNotExist()
    coVerify(exactly = 0) {
      val _ = library.replace(any(), any())
    }
    compose.onAllNodesWithText("Replace feed link")[1].performClick()
    coVerify {
      val _ = library.replace(id, feed)
    }
    verify { navigator.goBack() }
  }

  private fun enterLink(
    result: RssPreview = RssPreview.Ready(feed),
    origin: Origin = Origin.Default,
    replace: BookId? = null,
  ) {
    coEvery { library.preview(link) } returns result
    coEvery { library.add(any(), any()) } returns id
    val model =
      AddRssFeedViewModel(
        library,
        navigator,
        DispatcherProvider(),
        Destination.AddRssFeed(origin, replace),
      )
    compose.setContent {
      VoiceTheme { AddRssFeed(model) }
    }
    compose.onNode(hasSetTextAction()).performTextReplacement(link)
  }

  private fun tap(text: String) {
    compose.onNodeWithText(text).performClick()
  }
}
