package voice.core.scanner

import android.net.Uri
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.data.toUri

// Splits and joins the books of the folders where Voice finds the books. The next scan moves the
// place, the bookmarks and the history along.
@Inject
public class BookSplitter(
  private val audiobookFolders: AudiobookFolders,
  private val contents: FolderContentStore,
  private val dispatcherProvider: DispatcherProvider,
) {

  // the folders and files directly in the book, null for a book that can't be split
  public suspend fun splitCount(id: BookId): Int? {
    val book = folders().flatMap { it.books }.find { BookId(it.file.uri) == id } ?: return null
    return book.file.bookCandidates().size.takeIf { it > 1 }
  }

  public suspend fun split(id: BookId) {
    val _ = contents.updateData { it + (id.toUri() to FolderContent.Books) }
  }

  // the folder that holds all of these books, null when they can't be joined
  public suspend fun joinFolder(ids: List<BookId>): Uri? {
    return folders().firstNotNullOfOrNull { added ->
      val folders = ids.map { id -> added.books.find { BookId(it.file.uri) == id }?.folder?.uri }
      // the added folder is no book of its own, it holds the listener's library
      folders.distinct().singleOrNull()?.takeIf { it != added.uri }
    }
  }

  public suspend fun join(folder: Uri) {
    val _ = contents.updateData { it + (folder to FolderContent.Book) }
  }

  private suspend fun folders(): List<AddedFolder> {
    val stored = contents.data.first()
    val folders = audiobookFolders.all().first()[FolderType.Auto].orEmpty()
    return withContext(dispatcherProvider.io) {
      folders.map { folder ->
        val file = folder.documentFile
        AddedFolder(file.uri, file.findBooks { stored[it.uri] ?: it.guessContent() })
      }
    }
  }

  private class AddedFolder(
    val uri: Uri,
    val books: List<FoundBook>,
  )
}
