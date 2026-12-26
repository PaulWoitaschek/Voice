package voice.core.scanner

import android.net.Uri
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.documentfile.FileBasedDocumentFile

@RunWith(AndroidJUnit4::class)
class BookFinderTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val contents =
    MemoryStore(emptyMap<Uri, FolderContent>()).let { FolderContentStore(it.data, it::updateData) }
  private val finder = BookFinder(contents)

  @Test
  fun `a folder with 01 and 02 is one book`() = runTest {
    assertBooks(folder("01.mp3", "02.mp3"), Found(""))
  }

  @Test
  fun `a folder with CD 1 and CD 2 is one book`() = runTest {
    assertBooks(folder("CD 1/01.mp3", "CD 2/01.mp3"), Found(""))
  }

  @Test
  fun `a folder with CD1 - The Beginning and CD2 - The Escape is one book`() = runTest {
    assertBooks(folder("CD1 - The Beginning/01.mp3", "CD2 - The Escape/01.mp3"), Found(""))
  }

  @Test
  fun `a folder with Hobbit m4b and Dune m4b is two books`() = runTest {
    assertBooks(folder("Hobbit.m4b", "Dune.m4b"), Found("Hobbit.m4b"), Found("Dune.m4b"))
  }

  @Test
  fun `Rowling, Harry Potter, 1 m4b and 2 m4b is a series Harry Potter by Rowling with two books`() =
    runTest {
      assertBooks(
        folder("Rowling/Harry Potter/1.m4b", "Rowling/Harry Potter/2.m4b"),
        Found("Rowling/Harry Potter/1.m4b", "Rowling", series = "Harry Potter", part = "1"),
        Found("Rowling/Harry Potter/2.m4b", "Rowling", series = "Harry Potter", part = "2"),
      )
    }

  @Test
  fun `Rowling, Harry Potter with two numbered book folders is a series Harry Potter by Rowling with two books`() =
    runTest {
      assertBooks(
        folder(
          "Rowling/Harry Potter/1 Philosopher's Stone/01.mp3",
          "Rowling/Harry Potter/2 Chamber of Secrets/01.mp3",
        ),
        Found(
          "Rowling/Harry Potter/1 Philosopher's Stone",
          "Rowling",
          series = "Harry Potter",
          part = "1",
        ),
        Found(
          "Rowling/Harry Potter/2 Chamber of Secrets",
          "Rowling",
          series = "Harry Potter",
          part = "2",
        ),
      )
    }

  @Test
  fun `Harry Potter, 1 Philosopher's Stone with CD 1 and CD 2 has both CDs in book 1`() = runTest {
    assertBooks(
      folder(
        "Harry Potter/1 Philosopher's Stone/CD 1/01.mp3",
        "Harry Potter/1 Philosopher's Stone/CD 2/01.mp3",
      ),
      Found("Harry Potter/1 Philosopher's Stone", series = "Harry Potter", part = "1"),
    )
  }

  @Test
  fun `Discworld with Discworld 01 and Discworld 02 is a series Discworld with two books`() =
    runTest {
      assertBooks(
        folder("Discworld/Discworld 01/01.mp3", "Discworld/Discworld 02/01.mp3"),
        Found("Discworld/Discworld 01", series = "Discworld", part = "1"),
        Found("Discworld/Discworld 02", series = "Discworld", part = "2"),
      )
    }

  @Test
  fun `Woolf with Mrs Dalloway and To the Lighthouse is two books by Woolf`() = runTest {
    assertBooks(
      folder("Woolf/Mrs Dalloway/01.mp3", "Woolf/To the Lighthouse/01.mp3"),
      Found("Woolf/Mrs Dalloway", "Woolf"),
      Found("Woolf/To the Lighthouse", "Woolf"),
    )
  }

  @Test
  fun `Hobbit m4b, Dune and Woolf with two books is four books, two of them by Woolf`() = runTest {
    assertBooks(
      folder(
        "Hobbit.m4b",
        "Dune/01.mp3",
        "Woolf/Mrs Dalloway/01.mp3",
        "Woolf/To the Lighthouse/01.mp3",
      ),
      Found("Hobbit.m4b"),
      Found("Dune"),
      Found("Woolf/Mrs Dalloway", "Woolf"),
      Found("Woolf/To the Lighthouse", "Woolf"),
    )
  }

  @Test
  fun `Harry Potter with Part 1 and Part 2 is one book`() = runTest {
    assertBooks(
      folder("Harry Potter/Part 1/01.mp3", "Harry Potter/Part 2/01.mp3"),
      Found("Harry Potter"),
    )
  }

  @Test
  fun `The Swarm with Part 1 - The Beginning and Part 2 - The Escape is a series The Swarm with two books by accident`() =
    runTest {
      assertBooks(
        folder(
          "The Swarm/Part 1 - The Beginning/01.mp3",
          "The Swarm/Part 2 - The Escape/01.mp3",
        ),
        Found("The Swarm/Part 1 - The Beginning", series = "The Swarm", part = "1"),
        Found("The Swarm/Part 2 - The Escape", series = "The Swarm", part = "2"),
      )
    }

  @Test
  fun `Die drei with Folge 001 to 160 is one book with 160 chapters`() = runTest {
    val episodes = (1..160).map { "Die drei/Folge ${it.toString().padStart(3, '0')}.mp3" }

    assertBooks(folder(*episodes.toTypedArray()), Found("Die drei"))
  }

  @Test
  fun `choosing Harry Potter with two numbered book folders is two books without a series`() =
    runTest {
      assertBooks(
        folder("1 Philosopher's Stone/01.mp3", "2 Chamber of Secrets/01.mp3"),
        Found("1 Philosopher's Stone"),
        Found("2 Chamber of Secrets"),
      )
    }

  @Test
  fun `01 Dune, 02 Hobbit and 03 Emma is three books without a series`() = runTest {
    assertBooks(
      folder("01 Dune/01.mp3", "02 Hobbit/01.mp3", "03 Emma/01.mp3"),
      Found("01 Dune"),
      Found("02 Hobbit"),
      Found("03 Emma"),
    )
  }

  @Test
  fun `a late guess keeps the choice from the preview`() = runTest {
    val uri = folder("01.mp3", "02.mp3").toUri()
    contents.saveChoices(mapOf(uri to FolderContent.Books))

    contents.saveGuesses(mapOf(uri to FolderContent.Book))

    assertEquals(FolderContent.Books, contents.data.first()[uri])
  }

  @Test
  fun `a folder joined in the preview stays one book when files come in`() = runTest {
    val library = folder("Swarm/Part 1 - The Beginning/01.mp3", "Swarm/Part 2 - The Escape/01.mp3")
    contents.saveChoices(mapOf(File(library, "Swarm").toUri() to FolderContent.Book))
    assertBooks(library, Found("Swarm"))

    File(library, "Swarm/Bonus.m4b").createNewFile()
    File(library, "Swarm/Interview.m4b").createNewFile()
    File(library, "Swarm/Outtakes.m4b").createNewFile()

    assertBooks(library, Found("Swarm"))
  }

  @Test
  fun `12 loose MP3 files copied into a folder with 5 book folders and 2 M4B files keep the 7 books, and each MP3 file is a book`() =
    runTest {
      val books = (1..5).map { "Book $it/01.mp3" } + listOf("Hobbit.m4b", "Dune.m4b")
      val library = folder(*books.toTypedArray())
      assertEquals(expected = 7, actual = find(library).size)

      val loose = (1..12).map { "loose $it.mp3" }
      loose.forEach { File(library, it).createNewFile() }

      assertBooks(
        library,
        *((1..5).map { Found("Book $it") } +
            Found("Hobbit.m4b") +
            Found("Dune.m4b") +
            loose.map(::Found))
          .toTypedArray(),
      )
    }

  @Test
  fun `a new book folder in an added folder gets its books guessed and the result is kept`() =
    runTest {
      val library = folder("Hobbit.m4b", "Dune/01.mp3")
      assertBooks(library, Found("Hobbit.m4b"), Found("Dune"))

      File(library, "Emma").mkdirs()
      File(library, "Emma/01.mp3").createNewFile()
      File(library, "Emma/02.mp3").createNewFile()

      assertBooks(library, Found("Hobbit.m4b"), Found("Dune"), Found("Emma"))
      assertEquals(
        expected =
          mapOf(
            library.toUri() to FolderContent.Books,
            File(library, "Dune").toUri() to FolderContent.Book,
            File(library, "Emma").toUri() to FolderContent.Book,
          ),
        actual = contents.data.first(),
      )
    }

  @Test
  fun `a folder without audio files waits for its files before Voice keeps a result`() = runTest {
    val library = folder("Hobbit.m4b")
    File(library, "Emma").mkdirs()

    assertBooks(library, Found("Hobbit.m4b"))

    assertEquals(expected = setOf(library.toUri()), actual = contents.data.first().keys)
  }

  @Test
  fun `Woolf as one book with Mrs Dalloway and To the Lighthouse splits into two books by Woolf`() =
    runTest {
      val library = folder("Woolf/Mrs Dalloway/01.mp3", "Woolf/To the Lighthouse/01.mp3")
      contents.saveChoices(mapOf(File(library, "Woolf").toUri() to FolderContent.Book))
      assertBooks(library, Found("Woolf"))

      contents.saveChoices(mapOf(File(library, "Woolf").toUri() to FolderContent.Books))

      assertBooks(
        library,
        Found("Woolf/Mrs Dalloway", "Woolf"),
        Found("Woolf/To the Lighthouse", "Woolf"),
      )
    }

  private data class Found(
    val path: String,
    val author: String? = null,
    val series: String? = null,
    val part: String? = null,
  )

  private suspend fun find(folder: File) = finder.find(FileBasedDocumentFile(folder))

  private suspend fun assertBooks(
    folder: File,
    vararg expected: Found,
  ) {
    assertEquals(
      expected = expected.toSet(),
      actual =
        find(folder)
          .map {
            Found(
              path = it.file.uri.path!!.removePrefix(folder.path).removePrefix("/"),
              author = it.author,
              series = it.series,
              part = it.part,
            )
          }
          .toSet(),
    )
  }

  private fun folder(vararg paths: String): File {
    val folder = temporaryFolder.newFolder()
    paths.forEach { path ->
      File(folder, path).apply {
        parentFile!!.mkdirs()
        createNewFile()
      }
    }
    return folder
  }
}
