package voice.features.folderPicker.rss

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.common.DispatcherProvider
import voice.core.data.audioSeriesId
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.RssAdditions
import voice.core.freebooks.RssCatalog
import voice.core.freebooks.RssChanges
import voice.core.freebooks.RssChoice
import voice.core.freebooks.RssFeed
import voice.core.freebooks.RssFollow
import voice.core.freebooks.RssLibrary
import voice.core.freebooks.RssPreview
import voice.core.freebooks.RssSource
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

class RssSourcesTest {
  private val library = mockk<RssLibrary>()
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val id = audioSeriesId("rss/source/one")
  private val source = RssSource("source", "Radio", "WDR", 1)
  private val link = "https://example.org/stories"
  private val feed =
    RssFeed(
      link,
      "Radio",
      "WDR",
      null,
      listOf(FreeBookChapter("https://example.org/audio", "First", 12.minutes, 2)),
      serial = false,
    )
  private val saved = RssCatalog(feed, source.id, mapOf(id to "First"))

  private fun TestScope.model(destination: Destination.AddRssFeed) =
    AddRssFeedViewModel(
      library,
      navigator,
      DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
      destination,
      RssAdditions(),
    )

  @Test
  fun `settings opens the link field before the first book and a list after it`() = runTest {
    coEvery { library.sources() } returnsMany listOf(emptyList(), listOf(source))
    val settings = Destination.AddRssFeed(Origin.Default, sources = true)
    val first = model(settings)
    runCurrent()
    assertTrue(first.enteringLink)
    val later = model(settings)
    runCurrent()
    assertEquals(listOf(source), later.sources)
    coEvery { library.catalog(source.id) } returns saved
    later.openSource(source.id)
    runCurrent()
    assertEquals(saved, later.catalog)
    later.back()
    assertNull(later.catalog)
    later.addSource()
    assertTrue(later.enteringLink)
    later.back()
    assertEquals(listOf(source), later.sources)
    coVerify(exactly = 0) {
      val _ = library.preview(any())
    }
  }

  @Test
  fun `the same link opens the saved source and a failed refresh keeps it available`() = runTest {
    coEvery { library.preview(link) } returns RssPreview.Existing(id)
    coEvery { library.catalog(source.id) } returns saved
    coEvery { library.refresh(source.id) } returns null
    val model = model(Destination.AddRssFeed(Origin.Default))
    model.edit(link)
    model.submit()
    runCurrent()
    assertEquals(saved, model.catalog)
    model.refresh()
    runCurrent()
    assertEquals(saved, model.catalog)
    assertEquals(AddRssFeedViewModel.Message.RefreshFailed, model.message)
    coVerify(exactly = 0) {
      val _ = library.save(any(), any())
    }
  }

  @Test
  fun `a replacement needs confirmation and returns to the source`() = runTest {
    coEvery { library.catalog(source.id) } returns saved
    coEvery { library.preview(link) } returns RssPreview.Ready(feed)
    coEvery { library.replace(source.id, feed) } returns true
    val model = model(Destination.AddRssFeed(Origin.Default, sourceId = source.id))
    runCurrent()
    model.replaceLink()
    model.edit(link)
    model.submit()
    runCurrent()
    coVerify(exactly = 0) {
      val _ = library.replace(any(), any())
    }
    model.confirmReplacement()
    runCurrent()
    assertEquals(saved, model.catalog)
    coVerify(exactly = 1) {
      val _ = library.replace(source.id, feed)
    }
  }

  @Test
  fun `a refresh updates the provider in the list and changing a follow stays in the source`() =
    runTest {
      val current = saved.copy(owners = mapOf(feed.episodes.single().url to id))
      val renamed = source.copy(author = "Radio")
      coEvery { library.sources() } returnsMany listOf(listOf(source), listOf(renamed))
      coEvery { library.catalog(source.id) } returns current
      coEvery { library.refresh(source.id) } returns RssChanges(0, 0, 0)
      coEvery { library.save(any(), any()) } returns listOf(id)
      val model = model(Destination.AddRssFeed(Origin.Default, sources = true))
      runCurrent()
      model.openSource(source.id)
      runCurrent()
      model.refresh()
      runCurrent()
      assertEquals(listOf(renamed), model.sources)
      model.save(RssChoice(feed.episodes, scope = RssFollow("Radio", 2)))
      runCurrent()
      assertEquals(current, model.catalog)
      verify(exactly = 0) { navigator.setRoot(any()) }
    }

  @Test
  fun `a failed save stays on the preview and an existing curated book opens directly`() = runTest {
    coEvery { library.preview(link) } returns RssPreview.Ready(feed)
    coEvery { library.save(any(), any()) } returns emptyList()
    val model = model(Destination.AddRssFeed(Origin.Default))
    model.edit(link)
    model.submit()
    runCurrent()
    model.save(RssChoice(feed.episodes))
    runCurrent()
    assertEquals(AddRssFeedViewModel.Message.SaveFailed, model.message)
    assertEquals(feed, model.catalog?.feed)
    model.back()
    val book = audioSeriesId("novel")
    coEvery { library.preview(link) } returns RssPreview.Existing(book)
    model.submit()
    runCurrent()
    model.submit()
    runCurrent()
    verify { navigator.goTo(Destination.Playback(book)) }
  }
}
