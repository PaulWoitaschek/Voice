package voice.features.folderPicker.findBooks

import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.documentfile.FileBasedDocumentFactory
import voice.core.documentfile.nameWithoutExtension
import voice.core.scanner.BookPreview
import voice.core.scanner.BookPreviewer
import voice.core.scanner.FoundBook
import voice.core.scanner.MediaScanTrigger
import voice.features.folderPicker.MemoryDataStore
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@RunWith(AndroidJUnit4::class)
class FindBooksViewModelTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val audiobookFolders = mockk<AudiobookFolders>(relaxed = true)
  private val navigator = mockk<Navigator>(relaxed = true)
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val mediaScanTrigger = mockk<MediaScanTrigger>(relaxUnitFun = true)
  private val findBooksExperiment = mockk<FindBooksExperiment>(relaxUnitFun = true)
  private val folderContents = FolderContentStore(MemoryDataStore(emptyMap<Uri, FolderContent>()))
  private val bookPreviewer =
    mockk<BookPreviewer> {
      coEvery { preview(any()) } answers
        {
          val book = firstArg<FoundBook>()
          BookPreview(
            name = book.file.nameWithoutExtension(),
            author = book.author,
            duration = 2.hours,
          )
        }
    }

  @Test
  fun `the preview shows the books and series Voice found`() = runTest {
    val library =
      library(
        "Hobbit.m4b",
        "Woolf/Mrs Dalloway/01.mp3",
        "Rowling/Harry Potter/1 Philosopher's Stone/01.mp3",
        "Rowling/Harry Potter/2 Chamber of Secrets/01.mp3",
      )

    viewStates(viewModel(library)) {
      val viewState = awaitAnalyzed()
      assertEquals(expected = 4, actual = viewState.bookCount)
      assertEquals(
        expected =
          setOf(
            "Hobbit" to null,
            "Mrs Dalloway" to "Woolf",
            "Series Harry Potter, 2 books" to "Rowling",
          ),
        actual = viewState.entries.map { it.name() to it.author() }.toSet(),
      )
    }
  }

  @Test
  fun `in the preview, a tap on a series by accident and choosing one book makes it one book`() =
    runTest {
      val library =
        library("The Swarm/Part 1 - The Beginning/01.mp3", "The Swarm/Part 2 - The Escape/01.mp3")
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        val series = awaitAnalyzed().entries.single()
        assertEquals(expected = "Series The Swarm, 2 books", actual = series.name())

        viewModel.onEntryClick(series)
        val sheet = awaitSheet()
        assertEquals(
          expected =
            FindBooksViewState.Sheet(
              folderName = "The Swarm",
              selected = FolderContent.Books,
              guessed = FolderContent.Books,
              books = listOf("Part 1 - The Beginning", "Part 2 - The Escape"),
            ),
          actual = sheet.copy(books = sheet.books.sorted()),
        )
        viewModel.select(FolderContent.Book)

        assertEquals(
          expected = listOf("The Swarm"),
          actual = awaitBooks(1).entries.map { it.name() },
        )
      }
      verify { analytics.event("books_joined", mapOf("from" to "preview")) }
    }

  @Test
  fun `in the preview, a tap on a book with 160 episodes and choosing every folder or file is a book makes 160 books`() =
    runTest {
      val episodes = (1..160).map { "Die drei/Folge ${it.toString().padStart(3, '0')}.mp3" }
      val viewModel = viewModel(library(*episodes.toTypedArray()))

      viewStates(viewModel) {
        val book = awaitAnalyzed().entries.single()
        assertEquals(expected = "Die drei", actual = book.name())

        viewModel.onEntryClick(book)
        val sheet = awaitSheet()
        assertEquals(expected = FolderContent.Book, actual = sheet.selected)
        assertEquals(expected = FolderContent.Book, actual = sheet.guessed)
        assertEquals(expected = 160, actual = sheet.books.size)
        viewModel.select(FolderContent.Books)

        val viewState = awaitBooks(160)
        assertEquals(
          expected = listOf("Series Die drei, 160 books"),
          actual = viewState.entries.map { it.name() },
        )
      }
      verify { analytics.event("books_split", mapOf("from" to "preview")) }
    }

  @Test
  fun `in the preview, a folder split by accident is one book again after choosing one book again`() =
    runTest {
      val viewModel = viewModel(library("Emma/Intro.mp3", "Emma/Story.mp3", "Emma/Outro.mp3"))

      viewStates(viewModel) {
        viewModel.onEntryClick(awaitAnalyzed().entries.single())
        awaitSheet()
        viewModel.select(FolderContent.Books)
        val split = awaitBooks(3)

        viewModel.onEntryClick(split.entries.first())
        val sheet = awaitSheet()
        assertEquals(expected = "Emma", actual = sheet.folderName)
        assertEquals(expected = FolderContent.Book, actual = sheet.guessed)
        viewModel.select(FolderContent.Book)

        assertEquals(expected = listOf("Emma"), actual = awaitBooks(1).entries.map { it.name() })
      }
    }

  @Test
  fun `in the preview, a tap on one of ten loose files directly in the chosen folder does nothing, and there is no hint to tap`() =
    runTest {
      val viewModel = viewModel(library(*(1..10).map { "Book $it.m4b" }.toTypedArray()))

      viewStates(viewModel) {
        val viewState = awaitAnalyzed()
        assertEquals(expected = 10, actual = viewState.entries.size)
        assertEquals(
          expected = listOf<Uri?>(null),
          actual = viewState.entries.map { it.folder }.distinct(),
        )
        assertEquals(expected = false, actual = viewState.hint)

        viewModel.onEntryClick(viewState.entries.first())
        expectNoEvents()
      }
    }

  @Test
  fun `in the preview, a tap on the folder is one book below ten loose files asks how the chosen folder is organized`() =
    runTest {
      val viewModel = viewModel(library(*(1..10).map { "Book $it.m4b" }.toTypedArray()))

      viewStates(viewModel) {
        assertEquals(expected = true, actual = awaitAnalyzed().folderOption)

        viewModel.onFolderOptionClick()
        val sheet = awaitSheet()
        assertEquals(expected = "audiobooks", actual = sheet.folderName)
        assertEquals(expected = FolderContent.Books, actual = sheet.selected)
        assertEquals(expected = null, actual = sheet.parentName)
      }
    }

  @Test
  fun `in the preview, a tap on the book when the chosen folder is one book asks how the chosen folder is organized, and there is no button below the list`() =
    runTest {
      val viewModel = viewModel(library("01.mp3", "02.mp3"))

      viewStates(viewModel) {
        val viewState = awaitAnalyzed()
        assertEquals(expected = false, actual = viewState.folderOption)
        assertEquals(expected = true, actual = viewState.hint)

        viewModel.onEntryClick(viewState.entries.single())
        assertEquals(expected = "audiobooks", actual = awaitSheet().folderName)
      }
    }

  @Test
  fun `in the preview, a tap on Mrs Dalloway in Woolf asks how Mrs Dalloway is organized, with the third option Woolf is one book`() =
    runTest {
      val viewModel =
        viewModel(library("Woolf/Mrs Dalloway/01.mp3", "Woolf/To the Lighthouse/01.mp3"))

      viewStates(viewModel) {
        viewModel.onEntryClick(awaitAnalyzed().entries.first { it.name() == "Mrs Dalloway" })

        val sheet = awaitSheet()
        assertEquals(expected = "Mrs Dalloway", actual = sheet.folderName)
        assertEquals(expected = "Woolf", actual = sheet.parentName)
      }
    }

  @Test
  fun `in the preview, a tap on Mrs Dalloway in Woolf and choosing Woolf is one book makes one book Woolf`() =
    runTest {
      val viewModel =
        viewModel(library("Woolf/Mrs Dalloway/01.mp3", "Woolf/To the Lighthouse/01.mp3"))

      viewStates(viewModel) {
        viewModel.onEntryClick(awaitAnalyzed().entries.first { it.name() == "Mrs Dalloway" })
        awaitSheet()
        viewModel.joinParent()

        assertEquals(expected = listOf("Woolf"), actual = awaitBooks(1).entries.map { it.name() })
      }
      verify { analytics.event("books_joined", mapOf("from" to "preview")) }
    }

  @Test
  fun `in the preview, a tap on Orlando m4b in Woolf asks how Woolf is organized`() = runTest {
    val viewModel = viewModel(library("Woolf/Mrs Dalloway/01.mp3", "Woolf/Orlando.m4b"))

    viewStates(viewModel) {
      viewModel.onEntryClick(awaitAnalyzed().entries.first { it.name() == "Orlando" })

      val sheet = awaitSheet()
      assertEquals(expected = "Woolf", actual = sheet.folderName)
      assertEquals(expected = null, actual = sheet.parentName)
    }
  }

  @Test
  fun `in the preview, a tap on Dune directly in the chosen folder asks how Dune is organized, with two options`() =
    runTest {
      val viewModel = viewModel(library("Dune/01.mp3", "Dune/02.mp3", "Hobbit.m4b"))

      viewStates(viewModel) {
        viewModel.onEntryClick(awaitAnalyzed().entries.first { it.name() == "Dune" })

        val sheet = awaitSheet()
        assertEquals(expected = "Dune", actual = sheet.folderName)
        assertEquals(expected = null, actual = sheet.parentName)
      }
    }

  @Test
  fun `in the preview, a series in a folder with books can join that folder too`() = runTest {
    val viewModel =
      viewModel(
        library("Rowling/Harry Potter/1 Stone/01.mp3", "Rowling/Harry Potter/2 Chamber/01.mp3"),
      )

    viewStates(viewModel) {
      viewModel.onEntryClick(awaitAnalyzed().entries.single())

      val sheet = awaitSheet()
      assertEquals(expected = "Harry Potter", actual = sheet.folderName)
      assertEquals(expected = "Rowling", actual = sheet.parentName)
    }
  }

  @Test
  fun `adding keeps what Voice found and what the listener picked for each folder`() = runTest {
    val library = library("Hobbit.m4b", "Emma/01.mp3", "Emma/02.mp3", "Emma/03.mp3")
    val viewModel = viewModel(library)

    viewStates(viewModel) {
      viewModel.onEntryClick(awaitAnalyzed().entries.first { it.name() == "Emma" })
      awaitSheet()
      viewModel.select(FolderContent.Books)
      awaitBooks(4)
    }
    viewModel.add()
    runCurrent()

    assertEquals(
      expected =
        mapOf(
          library.toUri() to FolderContent.Books,
          File(library, "Emma").toUri() to FolderContent.Books,
        ),
      actual = folderContents.data.first(),
    )
    coVerifyOrder {
      findBooksExperiment.settle(findsOtherBooks = false)
      audiobookFolders.add(library.toUri(), FolderType.Auto)
    }
    verify { navigator.setRoot(Destination.BookOverview) }
  }

  @Test
  fun `a folder with 01 and 02 is added as one book`() = runTest {
    val library = library("01.mp3", "02.mp3")
    val viewModel = viewModel(library)

    viewStates(viewModel) {
      assertEquals(
        expected = listOf("audiobooks"),
        actual = awaitAnalyzed().entries.map { it.name() },
      )
    }
    viewModel.add()
    runCurrent()

    assertEquals(
      expected = mapOf(library.toUri() to FolderContent.Book),
      actual = folderContents.data.first(),
    )
  }

  @Test
  fun `saving an added folder keeps the pick and scans`() = runTest {
    val library = library("Emma/01.mp3", "Emma/02.mp3")
    val viewModel = viewModel(library, added = true)

    viewStates(viewModel) {
      viewModel.onEntryClick(awaitAnalyzed().entries.single())
      awaitSheet()
      viewModel.select(FolderContent.Books)
      awaitBooks(2)
    }
    viewModel.add()
    runCurrent()

    assertEquals(
      expected = mapOf(File(library, "Emma").toUri() to FolderContent.Books),
      actual = folderContents.data.first(),
    )
    verify { mediaScanTrigger.scan(restartIfScanning = true) }
    verify { navigator.goBack() }
    verify(exactly = 0) { audiobookFolders.add(any(), any()) }
  }

  @Test
  fun `an added folder shows what the listener picked before`() = runTest {
    val library = library("Emma/01.mp3", "Emma/02.mp3")
    folderContents.updateData { mapOf(File(library, "Emma").toUri() to FolderContent.Books) }

    viewStates(viewModel(library, added = true)) {
      val viewState = awaitBooks(2)
      assertEquals(expected = true, actual = viewState.editing)
    }
    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  private fun FindBooksViewState.Entry.name(): String =
    when (this) {
      is FindBooksViewState.Book -> book.name
      is FindBooksViewState.Series -> "Series $name, $bookCount books"
    }

  private fun FindBooksViewState.Entry.author(): String? =
    when (this) {
      is FindBooksViewState.Book -> book.author
      is FindBooksViewState.Series -> author
    }

  private fun library(vararg paths: String): File {
    val folder = temporaryFolder.newFolder("audiobooks")
    paths.forEach { path ->
      File(folder, path).apply {
        parentFile!!.mkdirs()
        createNewFile()
      }
    }
    return folder
  }

  private fun TestScope.viewModel(
    folder: File,
    added: Boolean = false,
  ) =
    FindBooksViewModel(
      dispatcherProvider = DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
      audiobookFolders = audiobookFolders,
      folderContents = folderContents,
      navigator = navigator,
      documentFileFactory = FileBasedDocumentFactory,
      bookPreviewer = bookPreviewer,
      mediaScanTrigger = mediaScanTrigger,
      analytics = analytics,
      findBooksExperiment = findBooksExperiment,
      uri = folder.toUri(),
      documentFile = DocumentFile.fromFile(folder),
      origin = Origin.Default,
      added = added,
    )

  private suspend fun TestScope.viewStates(
    viewModel: FindBooksViewModel,
    validate: suspend ReceiveTurbine<FindBooksViewState>.() -> Unit,
  ) {
    backgroundScope
      .launchMolecule(RecompositionMode.Immediate) {
        viewModel.viewState()
      }
      .test {
        validate()
        cancelAndIgnoreRemainingEvents()
      }
  }

  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitUntil(
    predicate: (FindBooksViewState) -> Boolean,
  ): FindBooksViewState {
    var viewState = awaitItem()
    while (!predicate(viewState)) {
      viewState = awaitItem()
    }
    return viewState
  }

  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitAnalyzed(): FindBooksViewState =
    awaitUntil { viewState ->
      !viewState.loading &&
        viewState.folderName.isNotEmpty() &&
        viewState.entries.none { it is FindBooksViewState.Book && it.book.duration == null }
    }

  @IgnorableReturnValue
  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitBooks(
    count: Int,
  ): FindBooksViewState = awaitUntil {
    !it.loading && it.bookCount == count && it.sheet == null
  }

  @IgnorableReturnValue
  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitSheet(): FindBooksViewState.Sheet =
    awaitUntil { it.sheet != null }.sheet!!
}
