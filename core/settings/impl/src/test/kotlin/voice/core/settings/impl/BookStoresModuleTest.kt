package voice.core.settings.impl

import android.app.Application
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.data.BookId
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderType
import voice.core.data.repo.BookContentRepo
import voice.core.data.supporter.SupporterStatus
import voice.core.datastore.StoreFactory

@RunWith(AndroidJUnit4::class)
class BookStoresModuleTest {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val factory = StoreFactory(Json.Default, application)

  @Test
  fun `a missing book cannot replace the saved selection`() = runTest {
    val file = application.saved("currentBook", "\"saved\"")
    val books = mockk<BookContentRepo>()
    coEvery { books.get(any()) } returns null
    val current = BookStoresModule.currentBook(factory, books)

    current.selectPlaying(BookId("missing"))

    assertEquals(BookId("saved"), current.data.first())
    current.clearIf { it == BookId("saved") }
    assertEquals("null", file.readText())
  }

  @Test
  fun `a tip keeps the saved subscription`() = runTest {
    application.saved("supporterStatus", """{"subscribedSince":42}""")
    val status = BookStoresModule.supporterStatus(factory)

    status.updateStatus { it.copy(tipped = true) }

    assertEquals(SupporterStatus(subscribedSince = 42, tipped = true), status.data.first())
  }

  @Test
  fun `each saved folder keeps its type`() = runTest {
    application.saved("audiobookFolders", """["root"]""")
    application.saved("SingleFolderAudiobookFolders", """["folder"]""")
    application.saved("SingleFileAudiobookFolders", """["file"]""")
    application.saved("AuthorAudiobookFolders", """["author"]""")
    application.saved("AutoAudiobookFolders", """["auto"]""")

    val folders = BookStoresModule.audiobookFolders(factory).all.first()

    assertEquals(setOf("root".toUri()), folders[FolderType.Root])
    assertEquals(setOf("folder".toUri()), folders[FolderType.SingleFolder])
    assertEquals(setOf("file".toUri()), folders[FolderType.SingleFile])
    assertEquals(setOf("author".toUri()), folders[FolderType.Author])
    assertEquals(setOf("auto".toUri()), folders[FolderType.Auto])
  }

  @Test
  fun `a scanned folder keeps its saved contents and report`() = runTest {
    application.saved("folderContents", """{"folder":"Book"}""")
    application.saved("guessReportedFolders", """["folder"]""")

    val contents = BookStoresModule.folderContents(factory).data.first()

    assertEquals(FolderContent.Book, contents["folder".toUri()])
    assertTrue(BookStoresModule.reportedFolders(factory).wasReported("folder".toUri()))
  }
}
