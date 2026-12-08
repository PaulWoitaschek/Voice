package voice.core.scanner

import android.net.Uri
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import voice.core.common.DispatcherProvider
import voice.core.data.BookId
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.DocumentFileWithUri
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

  // without a walk through the files, as the book actions wait for it
  public suspend fun locate(id: BookId): FoundBookLocation? {
    val added = addedFolderOf(id) ?: return null
    return FoundBookLocation(added.uri, id.toUri())
  }

  // the folder that holds all of these books, null when they are in more than one
  public suspend fun locateFolder(ids: List<BookId>): FoundBookLocation? {
    val added = ids.map { addedFolderOf(it) }.distinct().singleOrNull() ?: return null
    val stored = contents.data.first()
    val books =
      withContext(dispatcherProvider.io) {
        added.documentFile.findBooks { stored[it.uri] ?: it.guessContent() }
      }
    val folder =
      ids
        .map { id -> books.find { BookId(it.file.uri) == id }?.folder?.uri }
        .distinct()
        .singleOrNull() ?: return null
    // the chosen folder has no row in the preview
    if (folder == added.documentFile.uri) return null
    return FoundBookLocation(added.uri, folder)
  }

  // a book's uri starts with the uri of the folder it was found in
  private suspend fun addedFolderOf(id: BookId): DocumentFileWithUri? {
    return audiobookFolders.all().first()[FolderType.Auto].orEmpty().find {
      id.value.startsWith("${it.uri}/")
    }
  }
}
