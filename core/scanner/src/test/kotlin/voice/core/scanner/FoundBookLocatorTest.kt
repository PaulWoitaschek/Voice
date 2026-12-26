package voice.core.scanner

import android.net.Uri
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.DocumentFileWithUri
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.documentfile.FileBasedDocumentFile

@RunWith(AndroidJUnit4::class)
class FoundBookLocatorTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val contents =
    MemoryStore(emptyMap<Uri, FolderContent>()).let { FolderContentStore(it.data, it::updateData) }
  private val folders = mutableMapOf<FolderType, List<DocumentFileWithUri>>()
  private val audiobookFolders =
    mockk<AudiobookFolders> {
      every { all() } answers { flowOf(folders.toMap()) }
    }

  @Test
  fun `Die drei, one book with 160 files, is at its row in the added folder`() = runTest {
    val library =
      library(FolderType.Auto, *(1..160).map { "Die drei/Folge $it.mp3" }.toTypedArray())

    assertEquals(
      expected =
        FoundBookLocation(folder = library.toUri(), row = File(library, "Die drei").toUri()),
      actual = locator().locate(id(library, "Die drei")),
    )
  }

  @Test
  fun `Orlando m4b in Woolf is at the row Orlando`() = runTest {
    val library = library(FolderType.Auto, "Woolf/Orlando.m4b", "Woolf/Mrs Dalloway/01.mp3")

    assertEquals(
      expected =
        FoundBookLocation(
          folder = library.toUri(),
          row = File(library, "Woolf/Orlando.m4b").toUri(),
        ),
      actual = locator().locate(id(library, "Woolf/Orlando.m4b")),
    )
  }

  @Test
  fun `a file added on its own or a book from Audiobookshelf has no place in a preview`() =
    runTest {
      val file = File(library(FolderType.Root, "Hobbit.m4b"), "Hobbit.m4b")
      folders[FolderType.SingleFile] =
        listOf(DocumentFileWithUri(FileBasedDocumentFile(file), file.toUri()))

      assertEquals(expected = null, actual = locator().locate(BookId(file.toUri())))
      assertEquals(expected = null, actual = locator().locate(BookId("abs://item/1")))
    }

  @Test
  fun `a book from a folder with a layout has no place in a preview`() = runTest {
    val library = library(FolderType.Root, "Emma/01.mp3", "Emma/02.mp3")

    assertEquals(expected = null, actual = locator().locate(id(library, "Emma")))
  }

  @Test
  fun `the series The Swarm from one folder is at the row The Swarm`() = runTest {
    val library =
      library(
        FolderType.Auto,
        "The Swarm/Part 1 - The Beginning/01.mp3",
        "The Swarm/Part 2 - The Escape/01.mp3",
      )
    val books =
      listOf(
        id(library, "The Swarm/Part 1 - The Beginning"),
        id(library, "The Swarm/Part 2 - The Escape"),
      )

    assertEquals(
      expected =
        FoundBookLocation(folder = library.toUri(), row = File(library, "The Swarm").toUri()),
      actual = locator().locateFolder(books),
    )
  }

  @Test
  fun `a series from tags with books in two folders has no place in a preview`() = runTest {
    val library = library(FolderType.Auto, "Rowling/Stone/01.mp3", "Other/Chamber/01.mp3")

    assertEquals(
      expected = null,
      actual =
        locator().locateFolder(listOf(id(library, "Rowling/Stone"), id(library, "Other/Chamber"))),
    )
  }

  @Test
  fun `a series from tags with its books loose in the chosen folder has no place in a preview`() =
    runTest {
      val library = library(FolderType.Auto, "Dune 1.m4b", "Dune 2.m4b", "Emma/01.mp3")

      assertEquals(
        expected = null,
        actual =
          locator().locateFolder(listOf(id(library, "Dune 1.m4b"), id(library, "Dune 2.m4b"))),
      )
    }

  @Test
  fun `Hobbit m4b loose in the chosen folder is at the row Hobbit`() = runTest {
    val library = library(FolderType.Auto, "Hobbit.m4b", "Emma/01.mp3")

    assertEquals(
      expected =
        FoundBookLocation(folder = library.toUri(), row = File(library, "Hobbit.m4b").toUri()),
      actual = locator().locate(id(library, "Hobbit.m4b")),
    )
  }

  @Test
  fun `a series from a folder with a layout or from Audiobookshelf has no place in a preview`() =
    runTest {
      val library = library(FolderType.Author, "Saga/Stone/01.mp3", "Saga/Chamber/01.mp3")

      assertEquals(
        expected = null,
        actual =
          locator().locateFolder(listOf(id(library, "Saga/Stone"), id(library, "Saga/Chamber"))),
      )
      assertEquals(
        expected = null,
        actual = locator().locateFolder(listOf(BookId("abs://item/1"), BookId("abs://item/2"))),
      )
    }

  private fun TestScope.locator() =
    FoundBookLocator(
      audiobookFolders = audiobookFolders,
      contents = contents,
      dispatcherProvider = DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
    )

  private fun id(
    library: File,
    path: String,
  ) = BookId(File(library, path).toUri())

  private fun library(
    type: FolderType,
    vararg paths: String,
  ): File {
    val folder = temporaryFolder.newFolder()
    paths.forEach { path ->
      File(folder, path).apply {
        parentFile!!.mkdirs()
        createNewFile()
      }
    }
    folders[type] = listOf(DocumentFileWithUri(FileBasedDocumentFile(folder), folder.toUri()))
    return folder
  }
}
