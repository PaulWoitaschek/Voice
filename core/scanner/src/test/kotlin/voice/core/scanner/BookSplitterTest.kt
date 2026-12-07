package voice.core.scanner

import android.net.Uri
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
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
class BookSplitterTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val contents = FolderContentStore(MemoryDataStore(emptyMap<Uri, FolderContent>()))
  private val folders = mutableMapOf<FolderType, List<DocumentFileWithUri>>()
  private val audiobookFolders =
    mockk<AudiobookFolders> {
      every { all() } answers { flowOf(folders.toMap()) }
    }

  @Test
  fun `the actions of Die drei, one book with 160 files, offer to split into 160 books`() =
    runTest {
      val library =
        library(FolderType.Auto, *(1..160).map { "Die drei/Folge $it.mp3" }.toTypedArray())

      assertEquals(expected = 160, actual = splitter().splitCount(id(library, "Die drei")))
    }

  @Test
  fun `the split count is the number of folders and files directly in the book`() = runTest {
    val library =
      library(FolderType.Auto, "Book/CD 1/01.mp3", "Book/CD 1/02.mp3", "Book/CD 2/01.mp3", "x.m4b")

    assertEquals(expected = 2, actual = splitter().splitCount(id(library, "Book")))
  }

  @Test
  fun `a book with one file has no entry to split`() = runTest {
    val library = library(FolderType.Auto, "Emma/01.mp3", "Hobbit.m4b")

    assertEquals(expected = null, actual = splitter().splitCount(id(library, "Emma")))
    assertEquals(expected = null, actual = splitter().splitCount(id(library, "Hobbit.m4b")))
  }

  @Test
  fun `a book from a single file or from Audiobookshelf has no entry to split`() = runTest {
    val file = File(library(FolderType.Root, "Hobbit.m4b"), "Hobbit.m4b")
    folders[FolderType.SingleFile] =
      listOf(DocumentFileWithUri(FileBasedDocumentFile(file), file.toUri()))

    assertEquals(expected = null, actual = splitter().splitCount(BookId(file.toUri())))
    assertEquals(expected = null, actual = splitter().splitCount(BookId("abs://item/1")))
  }

  @Test
  fun `a book from a folder with a layout has no entry to split`() = runTest {
    val library = library(FolderType.Root, "Emma/01.mp3", "Emma/02.mp3")

    assertEquals(expected = null, actual = splitter().splitCount(id(library, "Emma")))
  }

  @Test
  fun `splitting a book keeps that every folder or file in it is a book`() = runTest {
    val library = library(FolderType.Auto, "Emma/01.mp3", "Emma/02.mp3")

    splitter().split(id(library, "Emma"))

    assertEquals(
      expected = mapOf(File(library, "Emma").toUri() to FolderContent.Books),
      actual = contents.data.first(),
    )
  }

  @Test
  fun `the series The Swarm from one folder can be joined into one book`() = runTest {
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

    val folder = splitter().joinFolder(books)
    assertEquals(expected = File(library, "The Swarm").toUri(), actual = folder)
    splitter().join(folder!!)

    assertEquals(
      expected = mapOf(File(library, "The Swarm").toUri() to FolderContent.Book),
      actual = contents.data.first(),
    )
  }

  @Test
  fun `a series from tags with books in two folders can't be joined`() = runTest {
    val library = library(FolderType.Auto, "Rowling/Stone/01.mp3", "Other/Chamber/01.mp3")

    assertEquals(
      expected = null,
      actual =
        splitter().joinFolder(listOf(id(library, "Rowling/Stone"), id(library, "Other/Chamber"))),
    )
  }

  @Test
  fun `a series whose books are directly in the added folder can't be joined`() = runTest {
    val library = library(FolderType.Auto, "Stone/01.mp3", "Chamber/01.mp3")

    assertEquals(
      expected = null,
      actual = splitter().joinFolder(listOf(id(library, "Stone"), id(library, "Chamber"))),
    )
  }

  @Test
  fun `a series from a folder with a layout or from Audiobookshelf can't be joined`() = runTest {
    val library = library(FolderType.Author, "Saga/Stone/01.mp3", "Saga/Chamber/01.mp3")

    assertEquals(
      expected = null,
      actual =
        splitter().joinFolder(listOf(id(library, "Saga/Stone"), id(library, "Saga/Chamber"))),
    )
    assertEquals(
      expected = null,
      actual = splitter().joinFolder(listOf(BookId("abs://item/1"), BookId("abs://item/2"))),
    )
  }

  private fun TestScope.splitter() =
    BookSplitter(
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
