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
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CompletableDeferred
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
import voice.core.documentfile.nameWithoutExtension
import voice.core.scanner.BookPreview
import voice.core.scanner.BookPreviewer
import voice.core.scanner.FoundBook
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
  private val tags = mutableMapOf<Uri, BookPreview>()
  private val bookPreviewer =
    mockk<BookPreviewer>().also { previewer ->
      // a book without tags is named after its file or folder, like in the library
      coEvery { previewer.preview(any()) } answers
        {
          val book = firstArg<FoundBook>()
          tags[book.file.uri] ?: BookPreview(book.file.nameWithoutExtension(), book.author, 1.hours)
        }
    }

  private fun tagged(
    uri: Uri,
    name: String,
    author: String? = null,
    duration: Duration = 1.hours,
  ) {
    tags[uri] = BookPreview(name, author, duration)
  }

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
  fun `in the preview, King with only The Stand m4b has no Join, so a tap on its row opens no sheet`() =
    runTest {
      val library = library("King/The Stand.m4b", "Dune/01.mp3", "Dune/02.mp3")
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        val viewState = awaitLoaded()
        assertEquals(
          expected = listOf("Dune · 2 chapters · Split", "King · 1 books", "  The Stand · 1 file"),
          actual = viewState.tree(),
        )
        val king =
          viewState.rows.filterIsInstance<FindBooksViewState.Entry>().first { it.name == "King" }

        assertEquals(expected = null, actual = king.action)

        viewModel.onRowClick(king)

        expectNoEvents()
      }
    }

  @Test
  fun `in the preview, a chosen folder with only The Stand m4b has no Join everything into one book`() =
    runTest {
      viewStates(viewModel(library("The Stand.m4b"))) {
        val viewState = awaitLoaded()
        assertEquals(expected = listOf("The Stand · 1 file"), actual = viewState.tree())
        assertEquals(expected = false, actual = viewState.joinAll)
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
  fun `in the preview, a tap on the row Die drei opens a sheet with Split into 160 books and the first names`() =
    runTest {
      val viewModel = viewModel(library(*episodes))

      viewStates(viewModel) {
        val viewState = awaitLoaded()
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
  fun `in the preview, a tap on the row Sanderson opens a sheet with Join into one book, its 3 books and 5 chapters`() =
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
  fun `in the preview, a tap on the joined Sanderson opens a sheet with the 3 books a split gives back`() =
    runTest {
      val library = library(*fantasy)
      val sanderson = File(library, "Fantasy/Sanderson").toUri()
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.join(sanderson)
        val joined =
          awaitBooks(1).rows.filterIsInstance<FindBooksViewState.Entry>().first {
            it.uri == sanderson
          }

        viewModel.onRowClick(joined)

        assertEquals(
          expected =
            FindBooksViewState.Sheet.Split(
              uri = sanderson,
              name = "Sanderson",
              books = listOf("1", "2", "Elantris"),
            ),
          actual = awaitSheet(),
        )
      }
    }

  @Test
  fun `the preview of DungeonCrawlerCarl_ep7 with the title tag Dungeon Crawler Carl by Matt Dinniman shows the file name first, then the title with author and duration`() =
    runTest {
      val library = library("DungeonCrawlerCarl_ep7.m4b")
      val file = File(library, "DungeonCrawlerCarl_ep7.m4b").toUri()
      tagged(file, name = "Dungeon Crawler Carl", author = "Matt Dinniman", duration = 14.hours)
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        val row = awaitLoaded().rows.single() as FindBooksViewState.Entry
        assertEquals(expected = "DungeonCrawlerCarl_ep7", actual = row.name)
        assertEquals(expected = Content.File, actual = row.content)
        assertEquals(expected = null, actual = row.preview)

        viewModel.onBooksVisible(setOf(file))

        val read = awaitRead(file)
        assertEquals(expected = "DungeonCrawlerCarl_ep7", actual = read.name)
        assertEquals(
          expected = BookPreview("Dungeon Crawler Carl", "Matt Dinniman", 14.hours),
          actual = read.preview,
        )
      }
    }

  @Test
  fun `the preview of the folder Dune as a book, with files with the album tag Dream in a Boat, shows Dune first, then Dream in a Boat`() =
    runTest {
      val library = library("Dune/01.mp3", "Dune/02.mp3", "Hobbit.m4b")
      val dune = File(library, "Dune").toUri()
      tagged(dune, name = "Dream in a Boat")
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        assertEquals(
          expected = listOf("Dune · 2 chapters · Split", "Hobbit · 1 file"),
          actual = awaitLoaded().tree(),
        )

        viewModel.onBooksVisible(setOf(dune))

        assertEquals(expected = "Dream in a Boat", actual = awaitRead(dune).preview?.name)
      }
    }

  @Test
  fun `the preview of the folder Woolf with books, with files with the artist tag Virginia Woolf, keeps the heading Woolf, and the books show Virginia Woolf`() =
    runTest {
      val library = library("Woolf/Mrs Dalloway/01.mp3", "Woolf/To the Lighthouse/01.mp3")
      val dalloway = File(library, "Woolf/Mrs Dalloway").toUri()
      tagged(dalloway, name = "Mrs Dalloway", author = "Virginia Woolf")
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        awaitLoaded()
        // a heading is no book, so asking for it reads nothing
        viewModel.onBooksVisible(setOf(File(library, "Woolf").toUri(), dalloway))

        val viewState = awaitUntil { state -> state.entry(dalloway)?.preview != null }
        assertEquals(
          expected = "Woolf",
          actual = viewState.entry(File(library, "Woolf").toUri())?.name,
        )
        assertEquals(
          expected = null,
          actual = viewState.entry(File(library, "Woolf").toUri())?.preview,
        )
        assertEquals(
          expected = "Virginia Woolf",
          actual = viewState.entry(dalloway)?.preview?.author,
        )
      }
      coVerify(exactly = 1) {
        val _ = bookPreviewer.preview(any())
      }
    }

  @Test
  fun `the preview of a file without tags keeps the file name`() = runTest {
    val library = library("untagged.mp3", "Hobbit.m4b")
    val file = File(library, "untagged.mp3").toUri()
    val viewModel = viewModel(library)

    viewStates(viewModel) {
      awaitLoaded()
      viewModel.onBooksVisible(setOf(file))

      val read = awaitRead(file)
      assertEquals(expected = "untagged", actual = read.name)
      assertEquals(expected = "untagged", actual = read.preview?.name)
    }
  }

  @Test
  fun `in the preview of a folder with 160 books, 3 of them on screen, Voice reads only the books on screen`() =
    runTest {
      val library =
        library(
          *(1..160).map { "Die drei/Folge ${it.toString().padStart(3, '0')}.m4b" }.toTypedArray(),
        )
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        val books =
          awaitLoaded().rows.filterIsInstance<FindBooksViewState.Entry>().filter {
            it.content == Content.File
          }
        assertEquals(expected = 3, actual = books.size)

        viewModel.onBooksVisible(books.map { it.uri }.toSet())
        val _ = awaitUntil { state -> books.all { state.entry(it.uri)?.preview != null } }

        // scrolling back to books that were read reads nothing again
        viewModel.onBooksVisible(emptySet())
        viewModel.onBooksVisible(books.map { it.uri }.toSet())
        runCurrent()
      }
      coVerify(exactly = 3) {
        val _ = bookPreviewer.preview(any())
      }
    }

  @Test
  fun `a book that scrolls away before Voice reads it is not read`() = runTest {
    val library = library("A.m4b", "B.m4b")
    val a = File(library, "A.m4b").toUri()
    val b = File(library, "B.m4b").toUri()
    val reading = CompletableDeferred<Unit>()
    coEvery { bookPreviewer.preview(match { it.file.uri == a }) } coAnswers
      {
        reading.await()
        BookPreview("A", null, 1.hours)
      }
    val viewModel = viewModel(library)

    viewStates(viewModel) {
      awaitLoaded()
      viewModel.onBooksVisible(setOf(a, b))
      runCurrent()
      viewModel.onBooksVisible(emptySet())
      runCurrent()
      reading.complete(Unit)
      runCurrent()
    }
    coVerify(exactly = 0) {
      val _ = bookPreviewer.preview(match { it.file.uri == b })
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
  fun `the preview of a folder that is being added starts in viewing, with no Split or Join, no Join everything into one book, and a tap on a row does nothing`() =
    runTest {
      val library = library(*woolf)
      val viewModel = viewModel(library, fixing = false)

      viewStates(viewModel) {
        val viewState = awaitLoaded()
        assertEquals(expected = false, actual = viewState.fixing)
        assertEquals(expected = false, actual = viewState.joinAll)
        assertEquals(
          expected =
            listOf(
              "Mrs Dalloway · 2 chapters",
              "Orlando · 1 file",
              "Diaries · Series · 2 books",
              "  1915 · 1 file",
              "  1916 · 1 file",
            ),
          actual = viewState.tree(),
        )

        viewModel.onRowClick(viewState.entry(File(library, "Diaries").toUri())!!)
        runCurrent()
        expectNoEvents()
      }
    }

  @Test
  fun `the preview of a chosen folder that is one book starts in viewing, with the one book and no Split`() =
    runTest {
      val library = library("01.mp3", "02.mp3")

      viewStates(viewModel(library, fixing = false)) {
        val viewState = awaitLoaded()
        assertEquals(expected = listOf("audiobooks · 2 chapters"), actual = viewState.tree())
        assertEquals(expected = 1, actual = viewState.bookCount)
        assertEquals(expected = false, actual = viewState.fixing)
      }
    }

  @Test
  fun `the preview from the folder settings starts in fixing, and back leaves the page`() =
    runTest {
      val library = library(*woolf)
      val viewModel = viewModel(library, added = true)

      viewStates(viewModel) {
        val viewState = awaitLoaded()
        assertEquals(expected = true, actual = viewState.fixing)
        assertEquals(expected = true, actual = viewState.joinAll)
        assertEquals(
          expected = "Mrs Dalloway · 2 chapters · Split",
          actual = viewState.tree().first(),
        )
      }
      viewModel.onCloseClick()

      verify { navigator.goBack() }
    }

  @Test
  fun `the preview from the library starts in fixing`() = runTest {
    val library = library(*woolf)
    val viewModel = viewModel(library, added = true, focus = File(library, "Diaries").toUri())

    viewStates(viewModel) {
      val viewState = awaitLoaded()
      assertEquals(expected = true, actual = viewState.fixing)
      assertEquals(
        expected = "Mrs Dalloway · 2 chapters · Split",
        actual = viewState.tree().first(),
      )
    }
  }

  @Test
  fun `Something looks wrong switches to fixing, and Done switches back to viewing`() = runTest {
    val library = library(*woolf)
    val viewModel = viewModel(library, fixing = false)

    viewStates(viewModel) {
      awaitLoaded()
      viewModel.onFixClick()
      val fixing = awaitUntil { it.fixing }
      assertEquals(expected = true, actual = fixing.joinAll)
      assertEquals(expected = "Mrs Dalloway · 2 chapters · Split", actual = fixing.tree().first())

      viewModel.onDoneClick()
      val viewing = awaitUntil { !it.fixing }
      assertEquals(expected = false, actual = viewing.joinAll)
      assertEquals(expected = "Mrs Dalloway · 2 chapters", actual = viewing.tree().first())
    }
    verify(exactly = 0) { navigator.goBack() }
  }

  @Test
  fun `back in fixing switches to viewing and stays on the page, back in viewing leaves the page`() =
    runTest {
      val library = library(*woolf)
      val viewModel = viewModel(library, fixing = false)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.onFixClick()
        awaitUntil { it.fixing }

        viewModel.onCloseClick()
        awaitUntil { !it.fixing }
        verify(exactly = 0) { navigator.goBack() }
      }
      viewModel.onCloseClick()

      verify(exactly = 1) { navigator.goBack() }
    }

  @Test
  fun `a Split in fixing stays after Done, and viewing counts the books again`() = runTest {
    val library = library(*woolf)
    val viewModel = viewModel(library, fixing = false)

    viewStates(viewModel) {
      assertEquals(expected = 4, actual = awaitLoaded().bookCount)
      viewModel.onFixClick()
      awaitUntil { it.fixing }
      viewModel.split(File(library, "Mrs Dalloway").toUri())
      awaitBooks(5)
      viewModel.onDoneClick()

      val viewing = awaitUntil { !it.fixing }
      assertEquals(expected = 5, actual = viewing.bookCount)
      assertEquals(
        expected =
          listOf(
            "Mrs Dalloway · Series · 2 books",
            "  01 · 1 file",
            "  02 · 1 file",
            "Orlando · 1 file",
            "Diaries · Series · 2 books",
            "  1915 · 1 file",
            "  1916 · 1 file",
          ),
        actual = viewing.tree(),
      )
    }
  }

  @Test
  fun `each tap on Something looks wrong sends find_books_fix_opened`() = runTest {
    val library = library(*woolf)
    val viewModel = viewModel(library, fixing = false)

    viewStates(viewModel) {
      awaitLoaded()
      viewModel.onFixClick()
      awaitUntil { it.fixing }
      viewModel.onDoneClick()
      awaitUntil { !it.fixing }
      viewModel.onFixClick()
      awaitUntil { it.fixing }
    }

    verify(exactly = 2) { analytics.event("find_books_fix_opened") }
  }

  private val woolf =
    arrayOf(
      "Mrs Dalloway/01.mp3",
      "Mrs Dalloway/02.mp3",
      "Orlando.m4b",
      "Diaries/1915.m4b",
      "Diaries/1916.m4b",
    )

  @Test
  fun `in the open preview, Join on Diaries below the books keeps the row Diaries in its place`() =
    runTest {
      val library = library(*woolf)
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.join(File(library, "Diaries").toUri())

        assertEquals(
          expected =
            listOf(
              "Mrs Dalloway · 2 chapters · Split",
              "Orlando · 1 file",
              "Diaries · 2 chapters · Split",
            ),
          actual = awaitBooks(3).tree(),
        )
      }
    }

  @Test
  fun `in the open preview, Split on Mrs Dalloway above Orlando keeps the row Mrs Dalloway in its place, with its books below it`() =
    runTest {
      val library = library(*woolf)
      val viewModel = viewModel(library)

      viewStates(viewModel) {
        awaitLoaded()
        viewModel.split(File(library, "Mrs Dalloway").toUri())

        assertEquals(
          expected =
            listOf(
              "Mrs Dalloway · Series · 2 books · Join",
              "  01 · 1 file",
              "  02 · 1 file",
              "Orlando · 1 file",
              "Diaries · Series · 2 books · Join",
              "  1915 · 1 file",
              "  1916 · 1 file",
            ),
          actual = awaitBooks(5).tree(),
        )
      }
    }

  @Test
  fun `a preview that is opened again after Join on Diaries shows the book Diaries first, with the books`() =
    runTest {
      val library = library(*woolf)
      val viewModel = viewModel(library, added = true)
      viewStates(viewModel) {
        awaitLoaded()
        viewModel.join(File(library, "Diaries").toUri())
        awaitBooks(3)
      }
      viewModel.add()
      runCurrent()

      viewStates(viewModel(library, added = true)) {
        assertEquals(
          expected =
            listOf(
              "Diaries · 2 chapters · Split",
              "Mrs Dalloway · 2 chapters · Split",
              "Orlando · 1 file",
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
      findBooksExperiment.settle(findsOtherBooks = false, preview = true)
      audiobookFolders.add(library.toUri(), FolderType.Auto)
    }
    verify { navigator.setRoot(Destination.BookOverview) }
  }

  @Test
  fun `a second tap on Add while the folder is being added adds it once`() = runTest {
    val library = library("Hobbit.m4b", "Emma.m4b")
    val viewModel = viewModel(library)

    viewStates(viewModel) {
      awaitLoaded()
    }
    viewModel.add()
    viewModel.add()
    runCurrent()

    coVerify(exactly = 1) { audiobookFolders.add(library.toUri(), FolderType.Auto) }
    verify(exactly = 1) { navigator.setRoot(Destination.BookOverview) }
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
    // most tests split and join, which a folder that is being added offers only in fixing
    fixing: Boolean = true,
  ) =
    FindBooksViewModel(
        dispatcherProvider =
          DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
        audiobookFolders = audiobookFolders,
        folderContents = folderContents,
        bookRepository = bookRepository,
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
        focus = focus,
      )
      .also { if (fixing && !added) it.onFixClick() }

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

  @IgnorableReturnValue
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

  private fun FindBooksViewState.entry(uri: Uri): FindBooksViewState.Entry? =
    rows.filterIsInstance<FindBooksViewState.Entry>().find { it.uri == uri }

  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitRead(
    uri: Uri,
  ): FindBooksViewState.Entry = awaitUntil { it.entry(uri)?.preview != null }.entry(uri)!!

  private suspend fun ReceiveTurbine<FindBooksViewState>.awaitSheet(): FindBooksViewState.Sheet =
    awaitUntil { it.sheet != null }.sheet!!
}
