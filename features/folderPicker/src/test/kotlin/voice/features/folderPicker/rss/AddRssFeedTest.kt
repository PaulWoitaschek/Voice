package voice.features.folderPicker.rss

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.audioSeriesId
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.RssAdditions
import voice.core.freebooks.RssCatalog
import voice.core.freebooks.RssChanges
import voice.core.freebooks.RssChoice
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
  private val link = "https://example.org/stories?key=private"
  private val feed =
    RssFeed(
      link,
      "Short stories",
      "WDR",
      null,
      listOf(FreeBookChapter("https://example.org/1", "First show", 20.minutes, 0)),
      serial = false,
    )

  @Test
  fun `a personal link only loads on Preview and Back keeps it editable without adding books`() {
    enterLink()
    coVerify(exactly = 0) {
      val _ = library.preview(any())
    }
    tap("Preview")

    compose.onNodeWithText("Short stories").assertExists()
    compose.onNodeWithText("WDR").assertExists()
    compose.onNodeWithText("1 chapter · 20 min").assertExists()
    compose.onNodeWithText("Add 1 book").assertExists()
    compose.onNodeWithText("Choose episodes").assertDoesNotExist()
    compose.onNodeWithContentDescription("Back").performClick()
    compose.onNodeWithText(link).assertExists()
    coVerify(exactly = 0) {
      val _ = library.save(any(), any())
    }
  }

  @Test
  fun `Back leaves the form while the preview is loading`() {
    val pending = CompletableDeferred<RssPreview>()
    enterLink()
    coEvery { library.preview(link) } coAnswers { pending.await() }
    tap("Preview")
    compose.onNodeWithContentDescription("Back").performClick()
    pending.complete(RssPreview.Ready(feed))
    compose.waitForIdle()
    verify(exactly = 1) { navigator.goBack() }
  }

  @Test
  fun `Back leaves a saved feed while the refresh finishes`() {
    val pending = CompletableDeferred<RssChanges>()
    coEvery { library.catalog("source") } returns RssCatalog(feed, sourceId = "source")
    coEvery { library.refresh("source") } coAnswers { pending.await() }
    val model =
      AddRssFeedViewModel(
        library,
        navigator,
        DispatcherProvider(),
        Destination.AddRssFeed(Origin.Default, sourceId = "source"),
        RssAdditions(),
      )
    compose.setContent { VoiceTheme { AddRssFeed(model) } }
    compose.onNodeWithContentDescription("Refresh feed").performClick()
    compose.onNodeWithContentDescription("Back").performClick()
    pending.complete(RssChanges(0, 0, 0))
    compose.waitForIdle()
    verify(exactly = 1) { navigator.goBack() }
  }

  @Test
  fun `a late refresh cannot reopen the catalog after Back to the link`() {
    val pending = CompletableDeferred<RssChanges>()
    val book = audioSeriesId("rss/source/book")
    coEvery { library.catalog("source") } returns RssCatalog(feed, sourceId = "source")
    coEvery { library.refresh("source") } coAnswers { pending.await() }
    enterLink(result = RssPreview.Existing(book))
    tap("Preview")
    compose.onNodeWithContentDescription("Refresh feed").performClick()
    compose.onNodeWithContentDescription("Back").performClick()
    pending.complete(RssChanges(0, 0, 0))
    compose.onNodeWithText(link).assertExists()
    tap("Preview")
    compose.onNodeWithContentDescription("Refresh feed").assertExists()
  }

  @Test
  fun `a mixed feed shows the first titles and omits an incomplete duration`() {
    val mixed =
      RssFeed(
        link,
        "Collection",
        null,
        null,
        feed.episodes + FreeBookChapter("https://example.org/2", "Second show", Duration.ZERO, 0),
        serial = false,
      )
    enterLink(result = RssPreview.Ready(mixed))
    tap("Preview")
    compose.onNodeWithText("2 episodes").assertExists()
    compose.onNodeWithText("First show").assertExists()
    compose.onNodeWithText("Second show").assertExists()
    compose.onNodeWithText("Add 2 books").assertDoesNotExist()
    tap("Second show")
    tap("Add 1 book")
    coVerify {
      val _ = library.save(RssCatalog(mixed), RssChoice(mixed.episodes.takeLast(1)))
    }
    verify { navigator.setRoot(Destination.BookOverview) }
  }

  @Test
  fun `adding the first RSS feed in setup opens the usual completion screen`() {
    enterLink(origin = Origin.Onboarding)
    tap("Preview")
    tap("Add 1 book")

    verify { navigator.goTo(Destination.OnboardingCompletion) }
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
      val _ = library.save(any(), any())
    }
  }

  @Test
  fun `a provider that does not respond offers Try again`() {
    enterLink(result = RssPreview.Unavailable)
    tap("Preview")
    compose.onNodeWithText("Couldn't load the feed.").assertExists()
    coEvery { library.preview(link) } returns RssPreview.Ready(feed)
    tap("Try again")
    compose.onNodeWithText("Add 1 book").assertExists()
  }

  private fun enterLink(
    result: RssPreview = RssPreview.Ready(feed),
    origin: Origin = Origin.Default,
  ) {
    coEvery { library.preview(link) } returns result
    coEvery { library.save(any(), any()) } returns listOf(BookId("book"))
    val model =
      AddRssFeedViewModel(
        library,
        navigator,
        DispatcherProvider(),
        Destination.AddRssFeed(origin),
        RssAdditions(),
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
