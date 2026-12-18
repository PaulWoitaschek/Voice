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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.audioSeriesId
import voice.core.data.freeBookId
import voice.core.freebooks.AudioSeriesCatalog
import voice.core.freebooks.AudioSeriesSource
import voice.core.freebooks.FreeBook
import voice.core.freebooks.FreeBookCatalog
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.FreeBookDetail
import voice.core.freebooks.FreeBookGenre
import voice.core.freebooks.FreeBookLanguage
import voice.core.freebooks.FreeBookLanguageStore
import voice.core.freebooks.FreeBookLibrary
import voice.core.freebooks.FreeBookPage
import voice.core.freebooks.FreeBookRating
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

class FreeBooksViewModelTest {

  private val sherlock = FreeBook("adventures_holmes", "The Adventures of Sherlock Holmes", "Doyle")
  private val emma = FreeBook("emma_librivox", "Emma", "Jane Austen")
  private val faust = FreeBook("faust_librivox", "Faust", "Goethe")
  private val sherlockDetail =
    FreeBookDetail(
      book = sherlock,
      chapters =
        List(12) { index ->
          FreeBookChapter(
            url = "https://archive.org/download/adventures_holmes/$index.mp3",
            name = "Chapter $index",
            duration = 55.minutes,
            size = 1000,
          )
        },
    )

  private val catalog =
    mockk<FreeBookCatalog> {
      coEvery { books(FreeBookLanguage.English, "", 1) } returns page(sherlock, emma)
      coEvery { books(FreeBookLanguage.German, "", 1) } returns page(faust)
      coEvery { detail("adventures_holmes") } returns sherlockDetail
    }
  private val wolf =
    FreeBook(
      identifier = "wolf-359",
      title = "Wolf 359",
      author = "Kinda Evil Genius Productions",
      series = AudioSeriesSource(feedUrl = "https://host.test/wolf", coverUrl = "wolf.jpg"),
    )
  private val sherlockAndCo =
    FreeBook(
      identifier = "sherlock-and-co",
      title = "Sherlock & Co.",
      author = "Goalhanger",
      series = AudioSeriesSource(feedUrl = "https://host.test/sherlock", coverUrl = "s.jpg"),
    )
  private val erdsee =
    FreeBook(
      identifier = "erdsee",
      title = "Erdsee",
      author = "ARD",
      series = AudioSeriesSource(feedUrl = "https://host.test/erdsee", coverUrl = "erdsee.jpg"),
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
      coEvery { series(FreeBookLanguage.English, "") } returns listOf(wolf, sherlockAndCo)
      coEvery { series(FreeBookLanguage.German, "") } returns listOf(erdsee)
      coEvery { detail(wolf) } returns wolfDetail
    }
  private val inLibrary = MutableStateFlow(emptySet<BookId>())
  private val library =
    mockk<FreeBookLibrary> {
      every { ids } returns inLibrary
      coEvery { add(any()) } answers
        {
          val id = firstArg<FreeBookDetail>().book.id
          inLibrary.value += id
          id
        }
    }
  private val languageStore = FreeBookLanguageStore(MemoryDataStore(FreeBookLanguage.English))
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val samplePlayer = FakeSamplePlayer()

  @Test
  fun `add books, test group, find free audiobooks, the most popular books in the language of the phone`() =
    runTest {
      states {
        assertEquals(
          expected = FreeBooksContent.Books(listOf(sherlock.shown(), emma.shown()), none),
          actual = awaitBooks(),
        )
      }
    }

  @Test
  fun `the free audiobooks, phone in German, open them the first time, German books and the language is German`() =
    runTest {
      languageStore.updateData { FreeBookLanguage.of(java.util.Locale.GERMANY) }

      states {
        val state = awaitState { it.content is FreeBooksContent.Books }
        assertEquals(expected = FreeBookLanguage.German, actual = state.language)
        assertEquals(
          expected = FreeBooksContent.Books(listOf(faust.shown()), none),
          actual = state.content,
        )
      }
    }

  @Test
  fun `the free audiobooks in German, choose English, the most popular English books`() = runTest {
    languageStore.updateData { FreeBookLanguage.German }
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onLanguageSelect(FreeBookLanguage.English)
      val state = awaitState {
        it.language == FreeBookLanguage.English && it.content is FreeBooksContent.Books
      }
      assertEquals(
        expected = FreeBooksContent.Books(listOf(sherlock.shown(), emma.shown()), none),
        actual = state.content,
      )
    }
    verify { analytics.event("free_books_language", mapOf("language" to "en")) }
  }

  @Test
  fun `the free audiobooks, English chosen before, open them again, English books`() = runTest {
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
  fun `the free audiobooks in English, search sherlock, English books with Sherlock, the most popular first`() =
    runTest {
      coEvery { catalog.books(FreeBookLanguage.English, "sherlock", 1) } returns page(sherlock)
      val viewModel = viewModel()

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.query.setTextAndPlaceCursorAtEnd(" sherlock ")
        assertEquals(
          expected = FreeBooksContent.Books(listOf(sherlock.shown()), none),
          actual = awaitBooks { it.books.size == 1 },
        )
      }
    }

  @Test
  fun `the free audiobooks in German, search sherlock, only German books`() = runTest {
    languageStore.updateData { FreeBookLanguage.German }
    val german = FreeBook("sherlock_de", "Die Abenteuer des Sherlock Holmes", "Doyle")
    coEvery { catalog.books(FreeBookLanguage.German, "sherlock", 1) } returns page(german)
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.query.setTextAndPlaceCursorAtEnd("sherlock")
      assertEquals(
        expected = FreeBooksContent.Books(listOf(german.shown()), none),
        actual = awaitBooks { it.books.first().identifier == "sherlock_de" },
      )
    }
    coVerify(exactly = 0) {
      val _ = catalog.books(FreeBookLanguage.English, any(), any())
    }
  }

  @Test
  fun `the free audiobooks, search for something that doesn't exist, no free audiobooks found`() =
    runTest {
      coEvery { catalog.books(FreeBookLanguage.English, "qwertz", 1) } returns page()
      val viewModel = viewModel()

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.query.setTextAndPlaceCursorAtEnd("qwertz")
        val state = awaitState { it.content is FreeBooksContent.Empty }
        assertEquals(expected = FreeBooksContent.Empty("qwertz"), actual = state.content)
      }
    }

  @Test
  fun `the free audiobooks, tap the genre mystery, only mystery books, the most popular first`() =
    runTest {
      coEvery { catalog.books(FreeBookLanguage.English, "", 1, FreeBookGenre.Mystery) } returns
        page(sherlock)
      val viewModel = viewModel()

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.onGenreSelect(FreeBookGenre.Mystery)

        val state = awaitState {
          it.genre == FreeBookGenre.Mystery && it.content is FreeBooksContent.Books
        }
        assertEquals(
          expected = FreeBooksContent.Books(listOf(sherlock.shown()), none),
          actual = state.content,
        )
      }
      verify(exactly = 1) { analytics.event("free_books_genre", mapOf("genre" to "mystery")) }
    }

  @Test
  fun `the genre mystery is chosen, tap it again, all books of the language`() = runTest {
    coEvery { catalog.books(FreeBookLanguage.English, "", 1, FreeBookGenre.Mystery) } returns
      page(sherlock)
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onGenreSelect(FreeBookGenre.Mystery)
      val _ = awaitBooks { it.books.size == 1 }
      viewModel.onGenreSelect(null)

      assertEquals(
        expected = FreeBooksContent.Books(listOf(sherlock.shown(), emma.shown()), none),
        actual = awaitBooks { it.books.size == 2 },
      )
    }
  }

  @Test
  fun `a genre without a book in the language says so and is no error`() = runTest {
    coEvery { catalog.books(FreeBookLanguage.English, "", 1, FreeBookGenre.Horror) } returns page()
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onGenreSelect(FreeBookGenre.Horror)

      val state = awaitState { it.content is FreeBooksContent.Empty }
      assertEquals(
        expected = FreeBooksContent.Empty(search = "", genre = FreeBookGenre.Horror),
        actual = state.content,
      )
    }
  }

  @Test
  fun `the sheet shows what the book is about and its stars from three reviews on`() = runTest {
    val rated = sherlock.copy(rating = FreeBookRating(average = 4.8, reviews = 13))
    val fewReviews = emma.copy(rating = FreeBookRating(average = 5.0, reviews = 2))
    coEvery { catalog.books(FreeBookLanguage.English, "", 1) } returns page(rated, fewReviews)
    coEvery { catalog.detail("adventures_holmes") } returns
      sherlockDetail.copy(description = "Twelve stories.")
    coEvery { catalog.detail("emma_librivox") } returns
      FreeBookDetail(book = emma, chapters = sherlockDetail.chapters)
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onBookClick("adventures_holmes")
      val sheet = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }.sheet!!
      assertEquals(expected = 4.8, actual = sheet.rating)
      assertEquals(
        expected = "Twelve stories.",
        actual = (sheet.detail as FreeBookSheetViewState.Detail.Loaded).description,
      )

      viewModel.onBookClick("emma_librivox")
      val second = awaitState {
        it.sheet?.book?.identifier == "emma_librivox" &&
          it.sheet.detail is FreeBookSheetViewState.Detail.Loaded
      }
      assertNull(second.sheet?.rating)
    }
  }

  @Test
  fun `a search asks one time for a word, not for each letter`() = runTest {
    coEvery { catalog.books(FreeBookLanguage.English, "sherlock", 1) } returns page(sherlock)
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
      val _ = catalog.books(any(), any(), any())
    }
  }

  @Test
  fun `a visit with searches counts one search, without what the listener typed`() = runTest {
    coEvery { catalog.books(FreeBookLanguage.English, any(), 1) } returns page(sherlock)
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.query.setTextAndPlaceCursorAtEnd("sherlock")
      testScheduler.advanceTimeBy(1000)
      viewModel.query.setTextAndPlaceCursorAtEnd("holmes")
      testScheduler.advanceTimeBy(1000)
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `the free audiobooks, offline, open them, the message and try again`() = runTest {
    coEvery { catalog.books(FreeBookLanguage.English, "", 1) } returns null
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitState { it.content == FreeBooksContent.Error }

      coEvery { catalog.books(FreeBookLanguage.English, "", 1) } returns page(sherlock)
      viewModel.onRetry()

      assertEquals(
        expected = FreeBooksContent.Books(listOf(sherlock.shown()), none),
        actual = awaitBooks(),
      )
    }
  }

  @Test
  fun `the free audiobooks, scroll to the end, the next books follow`() = runTest {
    coEvery { catalog.books(FreeBookLanguage.English, "", 1) } returns
      FreeBookPage(listOf(sherlock), hasMore = true)
    coEvery { catalog.books(FreeBookLanguage.English, "", 2) } returns
      FreeBookPage(listOf(emma), hasMore = false)
    val viewModel = viewModel()

    states(viewModel) {
      assertEquals(
        expected =
          FreeBooksContent.Books(listOf(sherlock.shown()), FreeBooksContent.More.Available),
        actual = awaitBooks(),
      )
      viewModel.onLoadMore()
      assertEquals(
        expected = FreeBooksContent.Books(listOf(sherlock.shown(), emma.shown()), none),
        actual = awaitBooks { it.more == none },
      )
    }
  }

  @Test
  fun `the next books that can't load offer to try again`() = runTest {
    coEvery { catalog.books(FreeBookLanguage.English, "", 1) } returns
      FreeBookPage(listOf(sherlock), hasMore = true)
    coEvery { catalog.books(FreeBookLanguage.English, "", 2) } returns null
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onLoadMore()
      val failed = awaitBooks { it.more == FreeBooksContent.More.Failed }
      assertEquals(expected = listOf(sherlock.shown()), actual = failed.books)
    }
  }

  @Test
  fun `the free audiobooks, tap a cover, the sheet with title, author, chapters, length and add to library`() =
    runTest {
      val viewModel = viewModel()

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.onBookClick("adventures_holmes")
        val state = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
        assertEquals(
          expected =
            FreeBookSheetViewState(
              book = sherlock.shown(),
              detail = FreeBookSheetViewState.Detail.Loaded(chapterCount = 12, duration = 11.hours),
            ),
          actual = state.sheet,
        )
      }
    }

  @Test
  fun `the sheet, tap play on the cover, the first chapter plays and the book stays out of the library`() =
    runTest {
      val viewModel = viewModel()

      states(viewModel) {
        openSherlock(viewModel)
        viewModel.onSampleClick()

        val state = awaitState { it.sample() == SampleState.Playing }
        assertEquals(expected = false, actual = state.sheet?.book?.inLibrary)
      }
      assertEquals(
        expected = listOf("https://archive.org/download/adventures_holmes/0.mp3"),
        actual = samplePlayer.played,
      )
      verify(exactly = 1) { analytics.event("free_book_sample", mapOf("kind" to "audiobook")) }
      assertEquals(expected = emptySet(), actual = inLibrary.value)
    }

  @Test
  fun `the sheet, a sample plays, tap the cover again, the sample stops`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      openSherlock(viewModel)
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
      openSherlock(viewModel)
      viewModel.onSampleClick()
      viewModel.onSheetDismiss()
    }

    assertEquals(expected = SampleState.Stopped, actual = samplePlayer.state.value)
  }

  @Test
  fun `the sheet, a sample plays, add to library, the sample stops`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      openSherlock(viewModel)
      viewModel.onSampleClick()
      viewModel.onAdd()
    }

    assertEquals(expected = SampleState.Stopped, actual = samplePlayer.state.value)
  }

  @Test
  fun `the sheet, a sample plays, leave the app, the sample stops`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      openSherlock(viewModel)
      viewModel.onSampleClick()
      viewModel.onStop()
    }

    assertEquals(expected = SampleState.Stopped, actual = samplePlayer.state.value)
  }

  @Test
  fun `a book that can't load says so in its sheet and loads with try again`() = runTest {
    coEvery { catalog.detail("adventures_holmes") } returns null
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onBookClick("adventures_holmes")
      val _ = awaitState { it.sheet?.detail == FreeBookSheetViewState.Detail.Error }

      coEvery { catalog.detail("adventures_holmes") } returns sherlockDetail
      viewModel.onDetailRetry()

      val _ = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
    }
  }

  @Test
  fun `a sheet that is closed is gone`() = runTest {
    val viewModel = viewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onBookClick("adventures_holmes")
      val _ = awaitState { it.sheet != null }
      viewModel.onSheetDismiss()
      assertNull(awaitState { it.sheet == null }.sheet)
    }
  }

  @Test
  fun `the sheet, in the onboarding, add to library, you're all set comes and the book is in the library with no folder`() =
    runTest {
      val viewModel = viewModel(Origin.Onboarding)

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.onBookClick("adventures_holmes")
        val _ = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
        viewModel.onAdd()
        val _ = awaitState { it.sheet == null }
      }

      coVerify {
        val _ = library.add(sherlockDetail)
      }
      verify(exactly = 1) { navigator.goTo(Destination.OnboardingCompletion) }
      verify { analytics.event("free_book_add", mapOf("count" to "1", "kind" to "audiobook")) }
    }

  @Test
  fun `the sheet, from the library, add to library, the library comes with the new book`() =
    runTest {
      inLibrary.value = setOf(freeBookId("emma_librivox"))
      val viewModel = viewModel(Origin.Default)

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.onBookClick("adventures_holmes")
        val _ = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
        viewModel.onAdd()
        val _ = awaitState { it.sheet == null }
      }

      coVerify {
        val _ = library.add(sherlockDetail)
      }
      verify(exactly = 1) { navigator.setRoot(Destination.BookOverview) }
      verify { analytics.event("free_book_add", mapOf("count" to "2", "kind" to "audiobook")) }
    }

  @Test
  fun `a book that is in the library is not added a second time`() = runTest {
    inLibrary.value = setOf(freeBookId("adventures_holmes"))
    val viewModel = viewModel(Origin.Default)

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onBookClick("adventures_holmes")
      val _ = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
      viewModel.onAdd()
      val _ = awaitState { it.sheet == null }
    }

    coVerify(exactly = 0) {
      val _ = library.add(any())
    }
    verify(exactly = 0) { analytics.event("free_book_add", any()) }
  }

  @Test
  fun `the free audiobooks, a book is in the library, its cover has a check mark`() = runTest {
    inLibrary.value = setOf(freeBookId("emma_librivox"))

    states {
      assertEquals(
        expected = listOf(sherlock.shown(), emma.shown(inLibrary = true)),
        actual = awaitBooks { books -> books.books.any { it.inLibrary } }.books,
      )
    }
  }

  @Test
  fun `add books, test group, find free audiobooks, the free audiobooks with two tabs, audio series is open`() =
    runTest {
      states(seriesViewModel()) {
        val state = awaitState { it.content is FreeBooksContent.Books }
        assertEquals(expected = FreeBooksTab.Series, actual = state.tab)
        assertEquals(
          expected = FreeBooksContent.Books(listOf(wolf.shown(), sherlockAndCo.shown()), none),
          actual = state.content,
        )
      }
      verify(exactly = 0) { analytics.event(any(), any()) }
      coVerify(exactly = 0) {
        val _ = seriesCatalog.detail(any())
      }
    }

  @Test
  fun `a language chosen on the series tab also applies to audiobooks`() = runTest {
    val viewModel = seriesViewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onLanguageSelect(FreeBookLanguage.German)
      val _ = awaitBooks { it.books == listOf(erdsee.shown()) }
      viewModel.onTabSelect(FreeBooksTab.Audiobooks)
      assertEquals(expected = listOf(faust.shown()), actual = awaitBooks().books)
    }
  }

  @Test
  fun `the free audiobooks, phone in German, the tab audio series, the German series and the language is German`() =
    runTest {
      languageStore.updateData { FreeBookLanguage.of(java.util.Locale.GERMANY) }

      states(seriesViewModel()) {
        val state = awaitState { it.content is FreeBooksContent.Books }
        assertEquals(expected = FreeBookLanguage.German, actual = state.language)
        assertEquals(
          expected = FreeBooksContent.Books(listOf(erdsee.shown()), none),
          actual = state.content,
        )
      }
    }

  @Test
  fun `the tab audio series, tap audiobooks, the books of LibriVox with the genres`() = runTest {
    coEvery { catalog.books(FreeBookLanguage.English, "", 1, FreeBookGenre.Mystery) } returns
      page(sherlock)
    val viewModel = seriesViewModel()

    states(viewModel) {
      val _ = awaitBooks()
      viewModel.onTabSelect(FreeBooksTab.Audiobooks)
      val state = awaitState {
        it.tab == FreeBooksTab.Audiobooks && it.content is FreeBooksContent.Books
      }
      assertEquals(
        expected = FreeBooksContent.Books(listOf(sherlock.shown(), emma.shown()), none),
        actual = state.content,
      )
      viewModel.onGenreSelect(FreeBookGenre.Mystery)
      val mystery = awaitState { it.genre == FreeBookGenre.Mystery && it.content.hasBooks(1) }
      assertEquals(
        expected = FreeBooksContent.Books(listOf(sherlock.shown()), none),
        actual = mystery.content,
      )
    }
  }

  @Test
  fun `a visit that opens the tab audiobooks counts it one time`() = runTest {
    val viewModel = seriesViewModel()

    viewModel.onTabSelect(FreeBooksTab.Audiobooks)
    viewModel.onTabSelect(FreeBooksTab.Series)
    viewModel.onTabSelect(FreeBooksTab.Audiobooks)

    verify(exactly = 1) { analytics.event("free_books_audiobooks_tab") }
  }

  @Test
  fun `the tab audiobooks, close the free audiobooks and open them again, audio series is open`() =
    runTest {
      val before = seriesViewModel()
      before.onTabSelect(FreeBooksTab.Audiobooks)
      before.onBack()

      states(seriesViewModel()) {
        assertEquals(expected = FreeBooksTab.Series, actual = awaitItem().tab)
      }
    }

  @Test
  fun `the tab audio series, search sherlock, only series with Sherlock in the title or the maker`() =
    runTest {
      coEvery { seriesCatalog.series(FreeBookLanguage.English, "sherlock") } returns
        listOf(sherlockAndCo)
      val viewModel = seriesViewModel()

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.query.setTextAndPlaceCursorAtEnd("sherlock")
        assertEquals(
          expected = FreeBooksContent.Books(listOf(sherlockAndCo.shown()), none),
          actual = awaitBooks { it.books.size == 1 },
        )
      }
      coVerify(exactly = 0) {
        val _ = catalog.books(any(), any(), any(), any())
      }
    }

  @Test
  fun `the tab audio series, search for something that doesn't exist, no audio series found`() =
    runTest {
      coEvery { seriesCatalog.series(FreeBookLanguage.English, "qwertz") } returns emptyList()
      val viewModel = seriesViewModel()

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.query.setTextAndPlaceCursorAtEnd("qwertz")
        val state = awaitState { it.content is FreeBooksContent.Empty }
        assertEquals(expected = FreeBooksContent.Empty("qwertz"), actual = state.content)
        assertEquals(expected = FreeBooksTab.Series, actual = state.tab)
      }
    }

  @Test
  fun `the tab audio series has no genre, also when one is chosen in the tab audiobooks`() =
    runTest {
      coEvery { catalog.books(FreeBookLanguage.English, "", 1, FreeBookGenre.Mystery) } returns
        page(sherlock)
      val viewModel = viewModel()

      states(viewModel) {
        val _ = awaitBooks()
        viewModel.onGenreSelect(FreeBookGenre.Mystery)
        val _ = awaitState { it.genre == FreeBookGenre.Mystery }
        viewModel.onTabSelect(FreeBooksTab.Series)
        val state = awaitState { it.tab == FreeBooksTab.Series && it.content.hasBooks(2) }
        assertNull(state.genre)
      }
    }

  @Test
  fun `the tab audio series, tap a cover, the sheet with title, maker, 61 episodes, length, text and add to library`() =
    runTest {
      val viewModel = seriesViewModel()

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
                  series = true,
                ),
            ),
          actual = state.sheet,
        )
      }
      coVerify(exactly = 0) {
        val _ = catalog.detail(any())
      }
    }

  @Test
  fun `the sheet, a feed with the mark explicit, explicit is next to the number of episodes`() =
    runTest {
      coEvery { seriesCatalog.detail(wolf) } returns wolfDetail.copy(explicit = true)
      val viewModel = seriesViewModel()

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
    val viewModel = seriesViewModel()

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
    val viewModel = seriesViewModel()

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
  fun `the sheet of a series, from the library, add to library, the library comes with the series as a book`() =
    runTest {
      inLibrary.value = setOf(freeBookId("emma_librivox"))
      val viewModel = seriesViewModel()

      states(viewModel) {
        openWolf(viewModel)
        viewModel.onAdd()
        val _ = awaitState { it.sheet == null }
      }

      coVerify {
        val _ = library.add(wolfDetail)
      }
      assertEquals(
        expected = setOf(freeBookId("emma_librivox"), audioSeriesId("wolf-359")),
        actual = inLibrary.value,
      )
      verify(exactly = 1) { navigator.setRoot(Destination.BookOverview) }
      verify { analytics.event("free_book_add", mapOf("count" to "2", "kind" to "series")) }
    }

  @Test
  fun `a series that is in the library has a check mark, a book with the same name has none`() =
    runTest {
      inLibrary.value = setOf(audioSeriesId("wolf-359"), freeBookId("sherlock-and-co"))

      states(seriesViewModel()) {
        assertEquals(
          expected = listOf(wolf.shown(inLibrary = true), sherlockAndCo.shown()),
          actual = awaitBooks { books -> books.books.any { it.inLibrary } }.books,
        )
      }
    }

  private fun FreeBooksContent.hasBooks(count: Int) =
    (this as? FreeBooksContent.Books)?.books?.size == count

  private val none = FreeBooksContent.More.None

  private fun page(vararg books: FreeBook) = FreeBookPage(books.toList(), hasMore = false)

  private fun FreeBook.shown(inLibrary: Boolean = false) =
    FreeBookViewState(
      identifier = identifier,
      title = title,
      author = author,
      cover = coverUrl,
      inLibrary = inLibrary,
    )

  private fun TestScope.viewModel(
    origin: Origin = Origin.Default,
    tab: FreeBooksTab = FreeBooksTab.Audiobooks,
  ) =
    FreeBooksViewModel(
        catalog = catalog,
        seriesCatalog = seriesCatalog,
        library = library,
        languageStore = languageStore,
        navigator = navigator,
        analytics = analytics,
        samplePlayer = samplePlayer,
        dispatcherProvider =
          DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
        origin = origin,
      )
      .also { if (tab == FreeBooksTab.Audiobooks) it.onTabSelect(tab) }

  private fun TestScope.seriesViewModel(origin: Origin = Origin.Default) =
    viewModel(origin, FreeBooksTab.Series)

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

  private suspend fun ReceiveTurbine<FreeBooksViewState>.openSherlock(
    viewModel: FreeBooksViewModel,
  ) {
    val _ = awaitBooks()
    viewModel.onBookClick("adventures_holmes")
    val _ = awaitState { it.sheet?.detail is FreeBookSheetViewState.Detail.Loaded }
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
