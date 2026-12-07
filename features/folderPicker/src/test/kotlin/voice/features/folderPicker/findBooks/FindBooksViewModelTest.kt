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
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.CustomMetadata
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.data.repo.BookRepository
import voice.core.documentfile.FileBasedDocumentFactory
import voice.core.featureflag.MemoryFeatureFlag
import voice.core.scanner.MediaScanTrigger
import voice.features.folderPicker.MemoryDataStore
import voice.features.folderPicker.findBooks.FindBooksViewState.Action
import voice.features.folderPicker.findBooks.FindBooksViewState.Content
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
  private val buttons = MemoryFeatureFlag(false)
  private val bookRepository =
    mockk<BookRepository>().also { repo ->
      coEvery { repo.get(any()) } returns null
    }

  private val fantasy =
    arrayOf(
      "Fantasy/Sanderson/Mistborn/1.m4b",
      "Fantasy/Sanderson/Mistborn/2.m4b",
      "Fantasy/Sanderson/Elantris/01.mp3",
      "Fantasy/Sanderson/Elantris/02.mp3",
      "Fantasy/Sanderson/Elantris/03.mp3",
    )
  private val episodes =
    (1..160).map { "Die drei/Folge ${it.toString().padStart(3, '0')}.mp3" }.toTypedArray()

  @Test
  fun `the preview of Fantasy, Sanderson with Mistborn 1 and 2 and Elantris 01 to 03 shows the folders as a tree`() =
    runTest {
      viewStates(viewModel(library(*fantasy))) {
        val viewState = awaitLoaded()
        assertEquals(expected = 3, actual = viewState.bookCount)
        assertEquals(
          expected =
            listOf(
              "Fantasy · 3 books · Join",
              "  Sanderson · 3 books · Join",
              "    Elantris · 3 chapters · Split",
              "    Mistborn · Series · 2 books · Join",
              "      1 · 1 file",
              "      2 · 1 file",
            ),
          actual = viewState.tree(),
        )
      }
    }

  @Test
  fun `in the preview, a tap on one of ten loose files directly in the chosen folder does nothing, and the row has no button`() =
    runTest {
      val viewModel = viewModel(library(*(1..10).map { "Book $it.m4b" }.toTypedArray()))

      viewStates(viewModel) {
        val viewState = awaitLoaded()
        assertEquals(expected = (1..10).map { "Book $it · 1 file" }, actual = viewState.tree())

        viewModel.onRowClick(viewState.rows.first() as FindBooksViewState.Entry)
        expectNoEvents()
      }
    }

  @Test
  fun `in the preview, Split on Die drei, one book with 160 files, makes a series with 160 books, 3 episodes and Show 157 more`() =
    runTest {
      val library = library(*episodes)
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        assertEquals(
          expected = listOf("Die drei · 160 chapters · Split"),
          actual = awaitLoaded().tree(),
        )

        viewModel.split(File(library, "Die drei").toUri())

        val viewState = awaitBooks(160)
        assertEquals(
          expected =
            listOf(
              "Die drei · Series · 160 books · Join",
              "  Folge 001 · 1 file",
              "  Folge 002 · 1 file",
              "  Folge 003 · 1 file",
              "  Show 157 more",
            ),
          actual = viewState.tree(),
        )

        viewModel.onShowMore(viewState.rows.last() as FindBooksViewState.More)
        assertEquals(expected = 161, actual = awaitItem().rows.size)
      }
      verify { analytics.event("books_split", mapOf("from" to "add")) }
    }

  @Test
  fun `in the preview, Join on the series The Swarm by accident makes The Swarm one book with 6 chapters`() =
    runTest {
      val library =
        library(
          *(1..3).map { "The Swarm/Part 1 - The Beginning/0$it.mp3" }.toTypedArray(),
          *(1..3).map { "The Swarm/Part 2 - The Escape/0$it.mp3" }.toTypedArray(),
        )
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        assertEquals(
          expected = "The Swarm · Series · 2 books · Join",
          actual = awaitLoaded().tree().first(),
        )

        viewModel.join(File(library, "The Swarm").toUri())

        assertEquals(
          expected = listOf("The Swarm · 6 chapters · Split"),
          actual = awaitBooks(1).tree(),
        )
      }
      verify { analytics.event("books_joined", mapOf("from" to "add")) }
    }

  @Test
  fun `in the preview, Join on Sanderson with Mistborn and Elantris makes Sanderson one book`() =
    runTest {
      val library = library(*fantasy)
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.join(File(library, "Fantasy/Sanderson").toUri())

        assertEquals(
          expected = listOf("Fantasy · 1 books · Join", "  Sanderson · 5 chapters · Split"),
          actual = awaitBooks(1).tree(),
        )
      }
    }

  @Test
  fun `in the preview, Split on the joined Sanderson makes Mistborn a series with two books again, and Elantris a book`() =
    runTest {
      val library = library(*fantasy)
      val sanderson = File(library, "Fantasy/Sanderson").toUri()
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        val before = awaitLoaded().tree()
        viewModel.join(sanderson)
        awaitBooks(1)
        viewModel.split(sanderson)

        assertEquals(expected = before, actual = awaitBooks(3).tree())
      }
    }

  @Test
  fun `in the preview, a folder below a joined folder is as the listener left it after Split`() =
    runTest {
      val library = library(*fantasy)
      val sanderson = File(library, "Fantasy/Sanderson").toUri()
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.join(File(library, "Fantasy/Sanderson/Mistborn").toUri())
        awaitBooks(2)
        viewModel.join(sanderson)
        awaitBooks(1)
        viewModel.split(sanderson)

        assertEquals(
          expected =
            listOf(
              "Fantasy · 2 books · Join",
              "  Sanderson · 2 books · Join",
              "    Elantris · 3 chapters · Split",
              "    Mistborn · 2 chapters · Split",
            ),
          actual = awaitBooks(2).tree(),
        )
      }
    }

  @Test
  fun `in the preview, Join on Fantasy that holds only Sanderson makes Fantasy one book`() =
    runTest {
      val library = library(*fantasy)
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.join(File(library, "Fantasy").toUri())

        assertEquals(
          expected = listOf("Fantasy · 5 chapters · Split"),
          actual = awaitBooks(1).tree(),
        )
      }
    }

  @Test
  fun `in the preview, Split on the joined Fantasy that holds only Sanderson makes Fantasy hold Sanderson again, as before`() =
    runTest {
      val library = library(*fantasy)
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        val before = awaitLoaded().tree()
        viewModel.join(File(library, "Fantasy").toUri())
        awaitBooks(1)
        viewModel.split(File(library, "Fantasy").toUri())

        assertEquals(expected = before, actual = awaitBooks(3).tree())
      }
    }

  @Test
  fun `in the preview, a book with one file and no folder has no Split`() = runTest {
    viewStates(viewModel(library("Emma/01.mp3", "Hobbit.m4b"))) {
      assertEquals(
        expected = listOf("Emma · 1 chapters", "Hobbit · 1 file"),
        actual = awaitLoaded().tree(),
      )
    }
  }

  @Test
  fun `in the preview, Join everything into one book on a chosen folder with three M4B files makes one book with the name of the chosen folder, with Split`() =
    runTest {
      val viewModel = viewModel(library("Hobbit.m4b", "Dune.m4b", "Emma.m4b"))

      viewStates(viewModel) {
        assertEquals(expected = true, actual = awaitLoaded().joinAll)

        viewModel.joinAll()

        val viewState = awaitBooks(1)
        assertEquals(
          expected = listOf("audiobooks · 3 chapters · Split"),
          actual = viewState.tree(),
        )
        assertEquals(expected = false, actual = viewState.joinAll)
      }
    }

  @Test
  fun `the preview of a chosen folder that is one book shows one row, and no Join everything into one book`() =
    runTest {
      viewStates(viewModel(library("01.mp3", "02.mp3"))) {
        val viewState = awaitLoaded()
        assertEquals(
          expected = listOf("audiobooks · 2 chapters · Split"),
          actual = viewState.tree(),
        )
        assertEquals(expected = false, actual = viewState.joinAll)
      }
    }

  @Test
  fun `in the preview with taps, a tap on the row Die drei opens a sheet with Split into 160 books and the first names`() =
    runTest {
      val viewModel = viewModel(library(*episodes))

      viewStates(viewModel) {
        val viewState = awaitLoaded()
        assertEquals(expected = false, actual = viewState.buttons)

        viewModel.onRowClick(viewState.rows.single() as FindBooksViewState.Entry)

        val sheet = awaitSheet() as FindBooksViewState.Sheet.Split
        assertEquals(expected = "Die drei", actual = sheet.name)
        assertEquals(expected = 160, actual = sheet.books.size)
        assertEquals(
          expected = listOf("Folge 001", "Folge 002", "Folge 003"),
          actual = sheet.books.take(3),
        )

        viewModel.split(sheet.uri)
        assertEquals(expected = null, actual = awaitBooks(160).sheet)
      }
    }

  @Test
  fun `in the preview with taps, a tap on the row Sanderson opens a sheet with Join into one book, its 3 books and 5 chapters`() =
    runTest {
      val library = library(*fantasy)
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        val sanderson =
          awaitLoaded().rows.filterIsInstance<FindBooksViewState.Entry>().first {
            it.name == "Sanderson"
          }

        viewModel.onRowClick(sanderson)

        assertEquals(
          expected =
            FindBooksViewState.Sheet.Join(
              uri = File(library, "Fantasy/Sanderson").toUri(),
              name = "Sanderson",
              books = 3,
              chapters = 5,
            ),
          actual = awaitSheet(),
        )
      }
    }

  @Test
  fun `in the preview with buttons, the rows have buttons and open no sheet`() = runTest {
    buttons.value = true

    viewStates(viewModel(library(*episodes))) {
      assertEquals(expected = true, actual = awaitLoaded().buttons)
    }
  }

  @Test
  fun `the preview of files with the album tag Dream in a Boat in the folder Dune names the row Dune`() =
    runTest {
      viewStates(viewModel(library("Dune/01.mp3", "Dune/02.mp3", "Hobbit.m4b"))) {
        assertEquals(
          expected = listOf("Dune · 2 chapters · Split", "Hobbit · 1 file"),
          actual = awaitLoaded().tree(),
        )
      }
    }

  @Test
  fun `a folder shows its books first and then its folders, also the chosen folder`() = runTest {
    val library =
      library(
        "Authors/Woolf/Orlando.m4b",
        "Authors/Woolf/Diaries/1915.m4b",
        "Authors/Woolf/Diaries/1916.m4b",
        "Authors/Woolf/Mrs Dalloway/01.mp3",
        "Authors/Woolf/Mrs Dalloway/02.mp3",
        "Zebra.m4b",
      )

    viewStates(viewModel(library)) {
      assertEquals(
        expected =
          listOf(
            "Zebra · 1 file",
            "Authors · 4 books · Join",
            "  Woolf · 4 books · Join",
            "    Mrs Dalloway · 2 chapters · Split",
            "    Orlando · 1 file",
            "    Diaries · Series · 2 books · Join",
            "      1915 · 1 file",
            "      1916 · 1 file",
          ),
        actual = awaitLoaded().tree(),
      )
    }
  }

  @Test
  fun `a folder in the chosen folder with more than 8 entries shows 3, the chosen folder shows everything`() =
    runTest {
      val authors = (1..9).map { "Author/Book $it.m4b" } + (1..9).map { "Loose $it.m4b" }

      viewStates(viewModel(library(*authors.toTypedArray()))) {
        val tree = awaitLoaded().tree()
        assertEquals(
          expected =
            listOf(
              "Author · Series · 9 books · Join",
              "  Book 1 · 1 file",
              "  Book 2 · 1 file",
              "  Book 3 · 1 file",
              "  Show 6 more",
            ),
          actual = tree.takeLast(5),
        )
        assertEquals(expected = 14, actual = tree.size)
      }
    }

  @Test
  fun `adding keeps what Voice found and what the listener changed for each folder`() = runTest {
    val library = library("Hobbit.m4b", "Emma/01.mp3", "Emma/02.mp3", "Emma/03.mp3")
    val viewModel = viewModel(library)

    viewStates(viewModel) {
      awaitLoaded()
      viewModel.split(File(library, "Emma").toUri())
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
      awaitLoaded()
    }
    viewModel.add()
    runCurrent()

    assertEquals(
      expected = mapOf(library.toUri() to FolderContent.Book),
      actual = folderContents.data.first(),
    )
  }

  @Test
  fun `in the folder settings, the preview takes effect with Save`() = runTest {
    val library = library("Emma/01.mp3", "Emma/02.mp3")
    val viewModel = viewModel(library, added = true)

    viewStates(viewModel) {
      assertEquals(expected = true, actual = awaitLoaded().editing)
      viewModel.split(File(library, "Emma").toUri())
      awaitBooks(2)
    }
    assertEquals(expected = emptyMap(), actual = folderContents.data.first())
    verify(exactly = 0) { mediaScanTrigger.scan(any()) }

    viewModel.add()
    runCurrent()

    assertEquals(
      expected = mapOf(File(library, "Emma").toUri() to FolderContent.Books),
      actual = folderContents.data.first(),
    )
    verify { mediaScanTrigger.scan(restartIfScanning = true) }
    verify { navigator.goBack() }
    verify(exactly = 0) { audiobookFolders.add(any(), any()) }
    verify(exactly = 0) { analytics.event("folder_review", any()) }
  }

  @Test
  fun `opened from the actions of Die drei, the preview is at the row Die drei, also in a long folder`() =
    runTest {
      val books =
        (1..12).map { "Europa/Book $it/01.mp3" } + (1..3).map { "Europa/Die drei/0$it.mp3" }
      val library = library(*books.toTypedArray())
      val dieDrei = File(library, "Europa/Die drei").toUri()

      viewStates(viewModel(library, added = true, focus = dieDrei)) {
        val viewState = awaitLoaded()
        val row = viewState.rows[viewState.focusedRow!!] as FindBooksViewState.Entry
        assertEquals(expected = "Die drei", actual = row.name)
        assertEquals(expected = 0, actual = viewState.rows.count { it is FindBooksViewState.More })
      }
    }

  @Test
  fun `opened from the actions of Orlando m4b in Woolf, the preview is at the row Orlando`() =
    runTest {
      val library = library("Woolf/Orlando.m4b", "Woolf/Mrs Dalloway/01.mp3", "Hobbit.m4b")
      val orlando = File(library, "Woolf/Orlando.m4b").toUri()

      viewStates(viewModel(library, added = true, focus = orlando)) {
        val viewState = awaitLoaded()
        assertEquals(
          expected = "  Orlando · 1 file",
          actual = viewState.tree()[viewState.focusedRow!!],
        )
      }
    }

  @Test
  fun `opened from the menu of the series The Swarm, the preview is at the row The Swarm`() =
    runTest {
      val library =
        library(
          "Hobbit.m4b",
          "The Swarm/Part 1 - The Beginning/01.mp3",
          "The Swarm/Part 2 - The Escape/01.mp3",
        )

      viewStates(viewModel(library, added = true, focus = File(library, "The Swarm").toUri())) {
        val viewState = awaitLoaded()
        assertEquals(
          expected = "The Swarm · Series · 2 books · Join",
          actual = viewState.tree()[viewState.focusedRow!!],
        )
      }
    }

  @Test
  fun `opened from the library, Die drei is split and back without Save leaves Die drei one book`() =
    runTest {
      val library = library(*episodes)
      val dieDrei = File(library, "Die drei").toUri()
      val viewModel = viewModel(library, added = true, focus = dieDrei)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.split(dieDrei)
        awaitBooks(160)
      }
      viewModel.onCloseClick()
      runCurrent()

      assertEquals(expected = emptyMap(), actual = folderContents.data.first())
      verify(exactly = 0) { mediaScanTrigger.scan(any()) }
      verify { analytics.event("books_split", mapOf("from" to "library")) }
    }

  @Test
  fun `in the folder settings, Join on the series The Swarm and Save keeps The Swarm as one book and scans`() =
    runTest {
      val library =
        library("The Swarm/Part 1 - The Beginning/01.mp3", "The Swarm/Part 2 - The Escape/01.mp3")
      val swarm = File(library, "The Swarm").toUri()
      val viewModel = viewModel(library, added = true)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.join(swarm)
        awaitBooks(1)
      }
      viewModel.add()
      runCurrent()

      assertEquals(
        expected = mapOf(swarm to FolderContent.Book),
        actual = folderContents.data.first(),
      )
      verify { mediaScanTrigger.scan(restartIfScanning = true) }
      verify { analytics.event("books_joined", mapOf("from" to "settings")) }
    }

  @Test
  fun `in the folder settings, Split on a book with a cover of its own and Save asks once, and Cancel leaves the book as it is`() =
    runTest {
      val library = library("Emma/01.mp3", "Emma/02.mp3", "Hobbit.m4b")
      val emma = File(library, "Emma").toUri()
      val book =
        mockk<Book> {
          every { custom } returns CustomMetadata(BookId(emma), cover = File("cover.jpg"))
        }
      coEvery { bookRepository.get(BookId(emma)) } returns book
      val viewModel = viewModel(library, added = true)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.split(emma)
        awaitBooks(3)

        viewModel.add()
        assertEquals(expected = true, actual = awaitItem().confirmSave)

        viewModel.onConfirmSaveDismiss()
        assertEquals(expected = false, actual = awaitItem().confirmSave)
      }

      assertEquals(expected = emptyMap(), actual = folderContents.data.first())
      verify(exactly = 0) { navigator.goBack() }
    }

  @Test
  fun `in the folder settings, Save asks once when a name the listener set gets lost`() = runTest {
    val library = library("Emma/01.mp3", "Emma/02.mp3", "Hobbit.m4b")
    val emma = File(library, "Emma").toUri()
    val book =
      mockk<Book> {
        every { custom } returns CustomMetadata(BookId(emma), name = "My Emma")
      }
    coEvery { bookRepository.get(BookId(emma)) } returns book
    val viewModel = viewModel(library, added = true)

    viewStates(viewModel) {
      awaitLoaded()
      viewModel.split(emma)
      awaitBooks(3)

      viewModel.add()
      assertEquals(expected = true, actual = awaitItem().confirmSave)
      assertEquals(expected = emptyMap(), actual = folderContents.data.first())

      viewModel.add()
      assertEquals(expected = false, actual = awaitItem().confirmSave)
    }

    assertEquals(
      expected = mapOf(emma to FolderContent.Books),
      actual = folderContents.data.first(),
    )
    verify(exactly = 1) { navigator.goBack() }
  }

  @Test
  fun `in the folder settings, Save asks nothing when no name or cover gets lost`() = runTest {
    val library = library("Emma/01.mp3", "Emma/02.mp3")
    val viewModel = viewModel(library, added = true)

    viewStates(viewModel) {
      awaitLoaded()
      viewModel.split(File(library, "Emma").toUri())
      awaitBooks(2)
      viewModel.add()
      runCurrent()
      expectNoEvents()
    }

    verify { navigator.goBack() }
  }

  private fun FindBooksViewState.tree(): List<String> = rows.map { row ->
    val text =
      when (row) {
        is FindBooksViewState.More -> "Show ${row.count} more"
        is FindBooksViewState.Entry ->
          listOfNotNull(
              row.name,
              when (val content = row.content) {
                Content.File -> "1 file"
                is Content.Book -> "${content.chapters} chapters"
                is Content.Books ->
                  (if (content.series) "Series · " else "") + "${content.count} books"
              },
              when (row.action) {
                Action.Split -> "Split"
                Action.Join -> "Join"
                null -> null
              },
            )
            .joinToString(" · ")
      }
    "  ".repeat(row.depth) + text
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
    focus: Uri? = null,
  ) =
    FindBooksViewModel(
      dispatcherProvider = DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
      audiobookFolders = audiobookFolders,
      folderContents = folderContents,
      bookRepository = bookRepository,
      navigator = navigator,
      documentFileFactory = FileBasedDocumentFactory,
      mediaScanTrigger = mediaScanTrigger,
      analytics = analytics,
      findBooksExperiment = findBooksExperiment,
      buttonsFlag = FindBooksButtonsFeatureFlag(buttons),
      uri = folder.toUri(),
      documentFile = DocumentFile.fromFile(folder),
      origin = Origin.Default,
      added = added,
      focus = focus,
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

  @IgnorableReturnValue
  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitLoaded(): FindBooksViewState =
    awaitUntil {
      !it.loading && it.folderName.isNotEmpty()
    }

  @IgnorableReturnValue
  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitBooks(
    count: Int,
  ): FindBooksViewState = awaitUntil {
    !it.loading && it.bookCount == count && it.sheet == null
  }

  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitSheet(): FindBooksViewState.Sheet =
    awaitUntil { it.sheet != null }.sheet!!
}
