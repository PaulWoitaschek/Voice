package voice.core.scanner

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import voice.core.analytics.api.Analytics
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.data.folders.ReportedFoldersStore
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.FileBasedDocumentFile
import voice.core.settings.AnalyticsConsentSetting
import voice.core.settings.Setting

@RunWith(AndroidJUnit4::class)
class FolderGuessTrackerTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val consent = AnalyticsConsentSetting(Setting(true))
  private val tracker =
    FolderGuessTracker(
      analytics,
      consent,
      MemoryStore(emptySet<Uri>()).let { ReportedFoldersStore(it.data, it::updateData) },
      BookFinder(
        MemoryStore(emptyMap<Uri, FolderContent>()).let {
          FolderContentStore(it.data, it::updateData)
        },
      ),
    )

  @Test
  fun `a listener who agrees to analytics later sends the result then`() = runTest {
    consent.value = false
    val library = folder("Hobbit.m4b", "Dune.m4b")

    track(FolderType.Root, library)
    verify(exactly = 0) { analytics.event(any(), any()) }

    consent.value = true
    track(FolderType.Root, library)
    verifyEvent(type = "Root", books = 2, guessed = 2)
  }

  @Test
  fun `one book with CD 1 and CD 2 has the same books, 1 and 1`() = runTest {
    track(FolderType.SingleFolder, folder("CD 1/01.mp3", "CD 2/01.mp3"))

    verifyEvent(type = "SingleFolder", books = 1, guessed = 1)
  }

  @Test
  fun `one book with named part folders is 1 book and 2 books, 1 split`() = runTest {
    val swarm = folder("Part 1 - The Beginning/01.mp3", "Part 2 - The Escape/01.mp3")

    track(FolderType.SingleFolder, swarm)

    verifyEvent(type = "SingleFolder", books = 1, guessed = 2, split = 1)
  }

  @Test
  fun `every folder is a book with two audiobook files has the same books, 2 and 2`() = runTest {
    track(FolderType.Root, folder("Hobbit.m4b", "Dune.m4b"))

    verifyEvent(type = "Root", books = 2, guessed = 2)
  }

  @Test
  fun `every folder is a book with a series folder is 1 book and 2 books, 1 split`() = runTest {
    val library = folder("Discworld/Mort/01.mp3", "Discworld/Mort/02.mp3", "Discworld/Eric/01.mp3")

    track(FolderType.Root, library)

    verifyEvent(type = "Root", books = 1, guessed = 2, split = 1)
  }

  @Test
  fun `every folder is a book with named CD folders is 2 books and 1 book, 1 joined`() = runTest {
    track(FolderType.Root, folder("CD1 - The Beginning/01.mp3", "CD2 - The Escape/01.mp3"))

    verifyEvent(type = "Root", books = 2, guessed = 1, joined = 1)
  }

  @Test
  fun `folders are authors with a series of audiobook files is 1 book and 2 books, 1 split`() =
    runTest {
      track(FolderType.Author, folder("Rowling/Harry Potter/1.m4b", "Rowling/Harry Potter/2.m4b"))

      verifyEvent(type = "Author", books = 1, guessed = 2, split = 1)
    }

  @Test
  fun `folders are authors with two book folders has the same books, 2 and 2`() = runTest {
    val library =
      folder(
        "Woolf/Mrs Dalloway/01.mp3",
        "Woolf/Mrs Dalloway/02.mp3",
        "Woolf/To the Lighthouse/01.mp3",
      )

    track(FolderType.Author, library)

    verifyEvent(type = "Author", books = 2, guessed = 2)
  }

  @Test
  fun `scanning a folder with a sent result again sends nothing`() = runTest {
    val library = folder("Hobbit.m4b")
    track(FolderType.Root, library)

    track(FolderType.Root, library)

    verify(exactly = 1) { analytics.event(any(), any()) }
  }

  @Test
  fun `adding a second folder after a sent result sends the result of the second folder`() =
    runTest {
      val first = folder("Hobbit.m4b")
      track(FolderType.Root, first)

      tracker.track(
        mapOf(
          FolderType.Root to listOf(FileBasedDocumentFile(first)),
          FolderType.SingleFolder to listOf(FileBasedDocumentFile(folder("01.mp3", "02.mp3"))),
        ),
      )

      verifyEvent(type = "Root", books = 1, guessed = 1)
      verifyEvent(type = "SingleFolder", books = 1, guessed = 1)
      verify(exactly = 2) { analytics.event(any(), any()) }
    }

  @Test
  fun `numbered and named disc folders are one book`() = runTest {
    val discs = listOf("07", "My Book - Disc 02", "Part 3", "Teil 4", "Vol. 5", "Tape 6", "Side 8")

    track(FolderType.Root, folder(*discs.map { "Book/$it/01.mp3" }.toTypedArray()))

    verifyEvent(type = "Root", books = 1, guessed = 1)
  }

  @Test
  fun `more chapter files than folders and whole books are one book`() = runTest {
    track(
      FolderType.Root,
      folder("Book/Hobbit.m4b", "Book/a.mp3", "Book/b.mp3", "Book/c.mp3", "Book/Dune/01.mp3"),
    )

    verifyEvent(type = "Root", books = 1, guessed = 1)
  }

  @Test
  fun `as many chapter files as folders and whole books are books of their own`() = runTest {
    track(FolderType.Root, folder("Book/Dune.m4b", "Book/intro.mp3", "Book/Mort/01.mp3"))

    verifyEvent(type = "Root", books = 1, guessed = 3, split = 1)
  }

  @Test
  fun `files over 200 MB are books of their own`() = runTest {
    val book = folder("part1.mp3", "part2.mp3")
    book.listFiles()!!.forEach {
      RandomAccessFile(it, "rw").use { file -> file.setLength(200_000_001) }
    }

    track(FolderType.SingleFolder, book)

    verifyEvent(type = "SingleFolder", books = 1, guessed = 2, split = 1)
  }

  @Test
  fun `a single file sends nothing`() = runTest {
    track(FolderType.SingleFile, File(folder("Hobbit.m4b"), "Hobbit.m4b"))

    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `a folder without access sends nothing`() = runTest {
    track(FolderType.Root, File(temporaryFolder.root, "gone"))

    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `a folder that can't be read does not stop the scan`() = runTest {
    val broken = mockk<CachedDocumentFile> { every { uri } throws IllegalStateException() }

    tracker.track(mapOf(FolderType.Root to listOf(broken)))

    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  private suspend fun track(
    type: FolderType,
    file: File,
  ) {
    tracker.track(mapOf(type to listOf(FileBasedDocumentFile(file))))
  }

  private fun verifyEvent(
    type: String,
    books: Int,
    guessed: Int,
    split: Int = 0,
    joined: Int = 0,
  ) {
    verify(exactly = 1) {
      analytics.event(
        "folder_guess",
        mapOf(
          "type" to type,
          "books" to books.toString(),
          "guessed" to guessed.toString(),
          "split" to split.toString(),
          "joined" to joined.toString(),
        ),
      )
    }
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
