package voice.features.freeBooks

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.audioSeriesId
import voice.core.freebooks.AudioSeriesCatalog
import voice.core.freebooks.FreeBook
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.FreeBookDetail
import voice.core.freebooks.FreeBookLanguage
import voice.core.freebooks.FreeBookLanguageStore
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.FreeBooksExperiment
import voice.core.freebooks.RssSource
import voice.core.freebooks.SeriesPick
import voice.core.freebooks.SeriesSection
import voice.core.store.Store
import voice.navigation.Destination
import voice.navigation.Destination.FreeBooks.Entry
import voice.navigation.Navigator
import voice.navigation.Origin

class FreeBooksViewModelTest {

  private val wolf =
    FreeBook(
      identifier = "wolf-359",
      title = "Wolf 359",
      author = "Kinda Evil Genius Productions",
      feedUrl = "https://host.test/wolf",
      coverUrl = "wolf.jpg",
    )
  private val sherlockAndCo =
    FreeBook(
      identifier = "sherlock-and-co",
      title = "Sherlock & Co.",
      author = "Goalhanger",
      feedUrl = "https://host.test/sherlock",
      coverUrl = "s.jpg",
    )
  private val erdsee =
    FreeBook(
      identifier = "erdsee",
      title = "Erdsee",
      author = "ARD",
      feedUrl = "https://host.test/erdsee",
      coverUrl = "erdsee.jpg",
    )
  private val wolfDetail =
    FreeBookDetail(
      book = wolf,
      chapters =
        List(61) { index ->
          FreeBookChapter(
            url = "https://host.test/wolf/${index + 1}.mp3",
            name = "Episode ${index + 1}",
            duration = 30.minutes,
            size = 1000,
          )
        },
      description = "Life aboard a space station.",
    )
  private val seriesCatalog =
    mockk<AudioSeriesCatalog> {
      coEvery { refresh() } returns false
      coEvery { series(FreeBookLanguage.English, "") } returns listOf(wolf, sherlockAndCo)
      coEvery { series(FreeBookLanguage.German, "") } returns listOf(erdsee)
      coEvery { detail(wolf) } returns wolfDetail
    }
  private val inLibrary = MutableStateFlow(emptySet<BookId>())
  private val saved = MutableStateFlow(listOf(RssSource("first", "Radio", "WDR", 2)))
  private val inTest = MutableStateFlow(true)
  private val library =
    mockk<FreeBookLibrary> {
      every { ids } returns inLibrary
      every { savedFeeds } returns saved
      coEvery { add(any()) } answers
        {
          val id = firstArg<FreeBookDetail>().book.id
          inLibrary.value += id
          id
        }
    }
  private val languageStore = FreeBookLanguageStore(Store(FreeBookLanguage.English))
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val samplePlayer = FakeSamplePlayer()

  @Test
  fun `the test group sees the catalog and can open a saved feed or add a new one`() = runTest {
    val viewModel = viewModel(entry = Entry.Settings)
    states(viewModel) {
      val state = awaitState { it.sources == saved.value && it.content is FreeBooksContent.Books }
      assertEquals(FreeBookLanguage.English, state.language)
      viewModel.onFeedClick("first")
      viewModel.onFeedClick(null)
      saved.value = emptyList()
      val _ = awaitState { it.sources == emptyList<RssSource>() }
    }
    testScheduler.runCurrent()
    verify { navigator.goTo(Destination.AddRssFeed(Origin.Default, sourceId = "first")) }
    verify { navigator.goTo(Destination.AddRssFeed(Origin.Default)) }
    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `the overview waits for the saved feeds before showing an add button`() = runTest {
    val feeds = MutableSharedFlow<List<RssSource>>()
    every { library.savedFeeds } returns feeds
    states(viewModel(entry = Entry.Tab)) {
      testScheduler.runCurrent()
      val loading = expectMostRecentItem()
      assertNull(loading.sources)
      assertNull(loading.content)
      feeds.emit(saved.value)
      val state = awaitState { it.content is FreeBooksContent.Books }
      assertEquals(saved.value, state.sources)
    }
  }

  @Test
  fun `a saved book does not enable sources or the catalog outside the test group`() = runTest {
    inTest.value = false
    inLibrary.value = setOf(wolf.id)
    states(viewModel(entry = Entry.Tab)) {
      testScheduler.runCurrent()
      val state = expectMostRecentItem()
      assertNull(state.sources)
      assertNull(state.content)
    }
    verify { navigator.goBack() }
    coVerify(exactly = 0) {
      val _ = seriesCatalog.series(any(), any())
      val _ = seriesCatalog.refresh()
    }
    assertEquals(0, saved.subscriptionCount.value)
  }

  @Test
  fun `turning off the test closes the shared screen and blocks stale taps`() = runTest {
    val viewModel = viewModel(entry = Entry.Tab)
    states(viewModel) {
      val _ = awaitState { it.sources == saved.value && it.content is FreeBooksContent.Books }
      inTest.value = false
      val state = awaitState { it.sources == null }
      assertNull(state.content)
      viewModel.onFeedClick("first")
    }
    testScheduler.runCurrent()
    verify(exactly = 0) { navigator.goTo(any()) }
    verify { navigator.goBack() }
  }

  @Test
  fun `onboarding stays on the catalog even if own feeds are available`() = runTest {
    states(viewModel(Origin.Onboarding)) {
      assertNull(awaitState { it.content is FreeBooksContent.Books }.sources)
    }
  }

  @Test
  fun `choosing English replaces the German series with English series`() = runTest {
    languageStore.updateData { FreeBookLanguage.German }
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onLanguageSelect(FreeBookLanguage.English)
      val state = awaitState {
        it.language == FreeBookLanguage.English && it.content is FreeBooksContent.Books
      }
      assertEquals(
        expected = FreeBooksContent.Books(listOf(wolf.shown(), sherlockAndCo.shown()), emptyMap()),
        actual = state.content,
      )
    }
    verify { analytics.event("free_books_language", mapOf("language" to "en")) }
  }

  @Test
  fun `the shelf remembers the selected language`() = runTest {
    languageStore.updateData { FreeBookLanguage.German }
    viewModel().onLanguageSelect(FreeBookLanguage.English)
    testScheduler.runCurrent()

    states {
      val state = awaitState { it.content is FreeBooksContent.Books }
      assertEquals(expected = FreeBookLanguage.English, actual = state.language)
    }
    assertEquals(expected = FreeBookLanguage.English, actual = languageStore.data.first())
  }

  @Test
  fun `the language that is already chosen is no change`() = runTest {
    viewModel().onLanguageSelect(FreeBookLanguage.English)
    testScheduler.runCurrent()

    verify(exactly = 0) { analytics.event("free_books_language", any()) }
  }

  @Test
  fun `opening Discover shows local results while the update runs and keeps the current search`() =
    runTest {
      val finished = CompletableDeferred<Boolean>()
      coEvery { seriesCatalog.refresh() } coAnswers { finished.await() }
      val updated = wolf.copy(title = "Wolf 359 updated")
      coEvery { seriesCatalog.series(FreeBookLanguage.English, "wolf") } returns
        listOf(wolf) andThen
        listOf(updated)
      val viewModel = viewModel(entry = Entry.Tab)
      states(viewModel) {
        assertEquals(2, awaitBooks().books.size)
        viewModel.query.setTextAndPlaceCursorAtEnd("wolf")
        assertEquals(listOf(wolf.shown()), awaitBooks { it.books.size == 1 }.books)
        finished.complete(true)
        val _ = awaitBooks { it.books == listOf(updated.shown()) }
        assertEquals("wolf", viewModel.query.text.toString())
      }
      coVerify(exactly = 1) {
        val _ = seriesCatalog.refresh()
      }
    }

  @Test
  fun `the full catalog keeps its order and typing immediately hides the picks without fetching feeds`() =
    runTest {
      val main = SeriesPick(SeriesSection.Tonight, 1, 2.hours, 1, "Mystery", "A locked room")
      val other = main.copy(position = 2, pitch = "For a change of scene")
      val first = wolf.copy(pick = other)
      val second = sherlockAndCo.copy(pick = main)
      coEvery { seriesCatalog.series(FreeBookLanguage.English, "") } returns listOf(first, second)
      coEvery { seriesCatalog.series(FreeBookLanguage.English, "wolf") } returns listOf(first)
      val viewModel = viewModel()

      states(viewModel) {
        val shelf = awaitBooks()
        assertEquals(listOf(wolf.shown(), sherlockAndCo.shown()), shelf.books)
        assertEquals(
          listOf(Recommendation(sherlockAndCo.shown(), main), Recommendation(wolf.shown(), other)),
          shelf.picks[SeriesSection.Tonight],
        )
        viewModel.query.setTextAndPlaceCursorAtEnd("wolf")
        assertEquals(emptyMap(), awaitBooks().picks)
        assertEquals(emptyMap(), awaitBooks { it.books.size == 1 }.picks)
        viewModel.query.setTextAndPlaceCursorAtEnd("")
        assertEquals(shelf, awaitBooks { it.books.size == 2 })
      }
      coVerify(exactly = 0) {
        val _ = seriesCatalog.detail(any())
      }
    }

  @Test
  fun `searches stay in the selected language`() = runTest {
    languageStore.updateData { FreeBookLanguage.German }
    coEvery { seriesCatalog.series(FreeBookLanguage.German, "sherlock") } returns emptyList()
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.query.setTextAndPlaceCursorAtEnd("sherlock")
      val state = awaitState { it.content is FreeBooksContent.Empty }
      assertEquals(expected = FreeBooksContent.Empty("sherlock"), actual = state.content)
    }
    coVerify(exactly = 0) {
      val _ = seriesCatalog.series(FreeBookLanguage.English, any())
    }
  }

  @Test
  fun `search waits until the listener stops typing`() = runTest {
    coEvery { seriesCatalog.series(FreeBookLanguage.English, "sherlock") } returns
      listOf(sherlockAndCo)
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      "sherlock".indices.forEach { end ->
        viewModel.query.setTextAndPlaceCursorAtEnd("sherlock".take(end + 1))
        testScheduler.advanceTimeBy(50)
      }
      val _ = awaitBooks { it.books.size == 1 }
    }
    coVerify(exactly = 2) {
      val _ = seriesCatalog.series(any(), any())
    }
  }

  @Test
  fun `a visit with searches counts one search, without what the listener typed`() = runTest {
    coEvery { seriesCatalog.series(FreeBookLanguage.English, any()) } returns listOf(sherlockAndCo)
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.query.setTextAndPlaceCursorAtEnd("sherlock")
      testScheduler.advanceTimeBy(1000)
      viewModel.query.setTextAndPlaceCursorAtEnd("holmes")
      testScheduler.advanceTimeBy(1000)
    }
    verify(exactly = 1) { analytics.event("free_books_search", emptyMap()) }
  }

  @Test
  fun `try again reloads the shelf after an error`() = runTest {
    coEvery { seriesCatalog.series(FreeBookLanguage.English, "") } returns null andThen listOf(wolf)
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitState { it.content == FreeBooksContent.Error }
      viewModel.onRetry()
      assertEquals(expected = listOf(wolf.shown()), actual = awaitBooks().books)
    }
  }

  @Test
  fun `the sheet, a sample plays, tap the cover again, the sample stops`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      openWolf(viewModel)
      viewModel.onSampleClick()
      val _ = awaitState { it.sample() == SampleState.Playing }
      viewModel.onSampleClick()

      val _ = awaitState { it.sample() == SampleState.Stopped }
    }
    assertEquals(expected = 1, actual = samplePlayer.played.size)
  }

  @Test
  fun `the sheet, a sample plays, close the sheet, the sample stops`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      openWolf(viewModel)
      viewModel.onSampleClick()
      viewModel.onSheetDismiss()
    }

    assertEquals(expected = SampleState.Stopped, actual = samplePlayer.state.value)
  }

  @Test
  fun `the sheet, a sample plays, add to library, the sample stops`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      openWolf(viewModel)
      viewModel.onSampleClick()
      viewModel.onAdd()
    }

    assertEquals(expected = SampleState.Stopped, actual = samplePlayer.state.value)
  }

  @Test
  fun `the sheet, a sample plays, leave the app, the sample stops`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      openWolf(viewModel)
      viewModel.onSampleClick()
      viewModel.onStop()
    }

    assertEquals(expected = SampleState.Stopped, actual = samplePlayer.state.value)
  }

  @Test
  fun `a sheet that is closed is gone`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onBookClick("wolf-359")
      val _ = awaitState { it.sheet != null }
      viewModel.onSheetDismiss()
      assertNull(awaitState { it.sheet == null }.sheet)
    }
  }

  @Test
  fun `adding a series during onboarding opens the completion screen`() = runTest {
    val viewModel = viewModel(Origin.Onboarding)

    states(viewModel) {
      openWolf(viewModel)
      viewModel.onAdd()
      val _ = awaitState { it.sheet == null }
    }

    coVerify {
      val _ = library.add(wolfDetail)
    }
    verify(exactly = 1) { navigator.goTo(Destination.OnboardingCompletion) }
    verify { analytics.event("free_book_add", mapOf("count" to "1", "kind" to "series")) }
  }

  @Test
  fun `a series in the library cannot be added twice`() = runTest {
    inLibrary.value = setOf(wolf.id)
    val viewModel = viewModel()

    states(viewModel) {
      openWolf(viewModel)
      viewModel.onAdd()
      val _ = awaitState { it.sheet == null }
    }

    coVerify(exactly = 0) {
      val _ = library.add(any())
    }
    verify(exactly = 0) { analytics.event("free_book_add", any()) }
  }

  @Test
  fun `opening the shelf shows the series without loading their feeds`() = runTest {
    states {
      val state = awaitState { it.content is FreeBooksContent.Books }
      assertEquals(
        expected = FreeBooksContent.Books(listOf(wolf.shown(), sherlockAndCo.shown()), emptyMap()),
        actual = state.content,
      )
    }
    verify(exactly = 0) { analytics.event(any(), any()) }
    coVerify(exactly = 0) {
      val _ = seriesCatalog.detail(any())
    }
  }

  @Test
  fun `a German phone starts with German series`() = runTest {
    languageStore.updateData { FreeBookLanguage.of(java.util.Locale.GERMANY) }

    states {
      val state = awaitState { it.content is FreeBooksContent.Books }
      assertEquals(expected = FreeBookLanguage.German, actual = state.language)
      assertEquals(
        expected = FreeBooksContent.Books(listOf(erdsee.shown()), emptyMap()),
        actual = state.content,
      )
    }
  }

  @Test
  fun `search shows matching series and ignores surrounding spaces`() = runTest {
    coEvery { seriesCatalog.series(FreeBookLanguage.English, "sherlock") } returns
      listOf(sherlockAndCo)
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.query.setTextAndPlaceCursorAtEnd(" sherlock ")
      assertEquals(
        expected = FreeBooksContent.Books(listOf(sherlockAndCo.shown()), emptyMap()),
        actual = awaitBooks { it.books.size == 1 },
      )
    }
  }

  @Test
  fun `tapping a cover shows the series and episode details`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onBookClick("wolf-359")
      val state = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
      assertEquals(
        expected =
          FreeBookSheetViewState(
            book = wolf.shown(),
            detail =
              FreeBookSheetViewState.Detail.Loaded(
                chapterCount = 61,
                duration = 30.hours + 30.minutes,
                description = "Life aboard a space station.",
              ),
          ),
        actual = state.sheet,
      )
    }
  }

  @Test
  fun `the sheet, a feed with the mark explicit, explicit is next to the number of episodes`() =
    runTest {
      coEvery { seriesCatalog.detail(wolf) } returns wolfDetail.copy(explicit = true)
      val viewModel = viewModel()

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.onBookClick("wolf-359")
        val state = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
        val detail = state.sheet?.detail as FreeBookSheetViewState.Detail.Loaded
        assertEquals(expected = true, actual = detail.explicit)
      }
    }

  @Test
  fun `the sheet of a series, tap play on the cover, episode 1 plays`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      openWolf(viewModel)
      viewModel.onSampleClick()
      val _ = awaitState { it.sample() == SampleState.Playing }
    }

    assertEquals(expected = listOf("https://host.test/wolf/1.mp3"), actual = samplePlayer.played)
    verify(exactly = 1) { analytics.event("free_book_sample", mapOf("kind" to "series")) }
    assertEquals(expected = emptySet(), actual = inLibrary.value)
  }

  @Test
  fun `the sheet of a series, without a network, the message and try again`() = runTest {
    coEvery { seriesCatalog.detail(wolf) } returns null andThen wolfDetail
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onBookClick("wolf-359")
      val failed = awaitState { it.sheet?.detail == FreeBookSheetViewState.Detail.Error }
      assertEquals(expected = wolf.shown(), actual = failed.sheet?.book)

      viewModel.onDetailRetry()
      val _ = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
    }
  }

  @Test
  fun `adding a series returns to the library with the new series`() = runTest {
    inLibrary.value = setOf(sherlockAndCo.id)
    val viewModel = viewModel()

    states(viewModel) {
      openWolf(viewModel)
      viewModel.onAdd()
      val _ = awaitState { it.sheet == null }
    }

    coVerify {
      val _ = library.add(wolfDetail)
    }
    assertEquals(
      expected = setOf(sherlockAndCo.id, audioSeriesId("wolf-359")),
      actual = inLibrary.value,
    )
    verify(exactly = 1) { navigator.setRoot(Destination.BookOverview) }
    verify { analytics.event("free_book_add", mapOf("count" to "2", "kind" to "series")) }
  }

  @Test
  fun `only series in the library have a check mark`() = runTest {
    inLibrary.value = setOf(audioSeriesId("wolf-359"))

    states {
      assertEquals(
        expected = listOf(wolf.shown(inLibrary = true), sherlockAndCo.shown()),
        actual = awaitBooks { books -> books.books.any { it.inLibrary } }.books,
      )
    }
  }

  private fun FreeBook.shown(inLibrary: Boolean = false) =
    FreeBookViewState(
      identifier = identifier,
      title = title,
      author = author,
      cover = coverUrl,
      inLibrary = inLibrary,
    )

  private fun TestScope.viewModel(origin: Origin = Origin.Default, entry: Entry = Entry.Catalog) =
    FreeBooksViewModel(
      seriesCatalog = seriesCatalog,
      library = library,
      languageStore = languageStore,
      navigator = navigator,
      analytics = analytics,
      samplePlayer = samplePlayer,
      dispatcherProvider = DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
      experiment = mockk<FreeBooksExperiment> { every { inTestGroup } returns inTest },
      destination = Destination.FreeBooks(origin, entry),
    )

  private suspend fun ReceiveTurbine<FreeBooksViewState>.openWolf(viewModel: FreeBooksViewModel) {
    val _ = awaitBooks()
    viewModel.onBookClick("wolf-359")
    val _ = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
  }

  private suspend fun TestScope.states(
    viewModel: FreeBooksViewModel = viewModel(),
    validate: suspend ReceiveTurbine<FreeBooksViewState>.() -> Unit,
  ) {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) { viewModel.viewState() }
      .test {
        validate()
        cancelAndIgnoreRemainingEvents()
      }
  }

  private suspend fun ReceiveTurbine<FreeBooksViewState>.awaitState(
    matches: (FreeBooksViewState) -> Boolean,
  ): FreeBooksViewState {
    while (true) {
      val state = awaitItem()
      if (matches(state)) return state
    }
  }

  private fun FreeBooksViewState.sample(): SampleState? =
    (sheet?.detail as? FreeBookSheetViewState.Detail.Loaded)?.sample

  private suspend fun ReceiveTurbine<FreeBooksViewState>.awaitBooks(
    matches: (FreeBooksContent.Books) -> Boolean = { true },
  ): FreeBooksContent.Books =
    awaitState { state -> (state.content as? FreeBooksContent.Books)?.let(matches) == true }.content
      as FreeBooksContent.Books
}

private class FakeSamplePlayer : SamplePlayer {

  override val state = MutableStateFlow(SampleState.Stopped)
  val played = mutableListOf<String>()

  override fun play(url: String) {
    played += url
    state.value = SampleState.Playing
  }

  override fun stop() {
    state.value = SampleState.Stopped
  }
}
