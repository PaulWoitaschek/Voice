package voice.core.scanner

import android.net.Uri
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType

// where a book or a series is in the folders where Voice finds the books
public data class FoundBookLocation(
  // the added folder
  val folder: Uri,
  // the book, or the folder that holds the books of a series
  val row: Uri,
)

@Inject
public class FoundBookLocator(
  private val audiobookFolders: AudiobookFolders,
  private val contents: FolderContentStore,
  private val dispatcherProvider: DispatcherProvider,
) {

  public suspend fun locate(id: BookId): FoundBookLocation? {
    return folders().firstNotNullOfOrNull { added ->
      added.books
        .find { BookId(it.file.uri) == id }
        ?.let { FoundBookLocation(added.uri, it.file.uri) }
    }
  }

  // the folder that holds all of these books, null when they are in more than one
  public suspend fun locateFolder(ids: List<BookId>): FoundBookLocation? {
    return folders().firstNotNullOfOrNull { added ->
      val folders = ids.map { id -> added.books.find { BookId(it.file.uri) == id }?.folder?.uri }
      folders.distinct().singleOrNull()?.let { FoundBookLocation(added.uri, it) }
    }
  }

  private suspend fun folders(): List<AddedFolder> {
    val stored = contents.data.first()
    val folders = audiobookFolders.all().first()[FolderType.Auto].orEmpty()
    return withContext(dispatcherProvider.io) {
      folders.map { folder ->
        AddedFolder(
          uri = folder.uri,
          books = folder.documentFile.findBooks { stored[it.uri] ?: it.guessContent() },
        )
      }
    }
  }

  private class AddedFolder(
    val uri: Uri,
    val books: List<FoundBook>,
  )
}
