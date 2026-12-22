package voice.core.data

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookIdTest {

  private val authority = "com.android.externalstorage.documents"
  private val audiobooks = DocumentsContract.buildTreeDocumentUri(authority, "primary:Audiobooks")

  @Test
  fun `a book in a folder is in it`() {
    val book = bookIn(audiobooks, "primary:Audiobooks/Dune")

    assertTrue(book.isIn(audiobooks))
  }

  @Test
  fun `a folder added as a book is in it`() {
    val book = bookIn(audiobooks, "primary:Audiobooks")

    assertTrue(book.isIn(audiobooks))
  }

  @Test
  fun `a book from another folder isn't in it`() {
    val kids = DocumentsContract.buildTreeDocumentUri(authority, "primary:Audiobooks/Kids")
    val book = bookIn(kids, "primary:Audiobooks/Kids/Gruffalo")

    assertFalse(book.isIn(audiobooks))
    assertTrue(book.isIn(kids))
  }

  @Test
  fun `nothing is in a single file`() {
    val file = DocumentsContract.buildDocumentUri(authority, "primary:Dune.m4b")
    val book = BookId(file)

    assertFalse(book.isIn(file))
    assertFalse(book.isIn(audiobooks))
    assertFalse(bookIn(audiobooks, "primary:Audiobooks/Dune").isIn(file))
  }

  @Test
  fun `all books from one personal feed share a source separate from the catalog`() {
    val book = audioSeriesId("rss/one/1")
    assertTrue(book.isStreamed)
    assertEquals("one", book.rssFeedId)
    assertEquals(book.rssFeedId, audioSeriesId("rss/one/2").rssFeedId)
    assertNull(audioSeriesId("wolf-359").rssFeedId)
    assertNull(BookId("abs://item/one").rssFeedId)
  }

  @Test
  fun `an audio series is streamed and doesn't belong to a server`() {
    val series = audioSeriesId("wolf-359")

    assertEquals("wolf-359", series.audioSeriesIdentifier)
    assertTrue(series.isAudioSeries)
    assertTrue(series.isStreamed)
    assertFalse(series.isRemote)
    assertFalse(series.isIn(audiobooks))
  }

  @Test
  fun `a server book is streamed and no audio series`() {
    val serverBook = BookId("abs://item/dune")

    assertTrue(serverBook.isStreamed)
    assertFalse(serverBook.isAudioSeries)
    assertNull(serverBook.audioSeriesIdentifier)
  }

  @Test
  fun `a book in a folder isn't streamed`() {
    assertFalse(bookIn(audiobooks, "primary:Audiobooks/Dune").isStreamed)
  }

  @Test
  fun `a book from a server isn't in a folder`() {
    assertFalse(BookId("abs://item/dune").isIn(audiobooks))
  }

  private fun bookIn(
    folder: Uri,
    documentId: String,
  ) = BookId(DocumentsContract.buildDocumentUriUsingTree(folder, documentId))
}
