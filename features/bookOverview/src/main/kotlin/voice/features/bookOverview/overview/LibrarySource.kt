package voice.features.bookOverview.overview

import android.net.Uri
import voice.core.data.Book
import voice.core.data.isIn
import voice.core.data.isRemote
import voice.core.settings.LibrarySource

internal fun Book.source(folders: List<Uri>): LibrarySource? {
  return if (id.isRemote) {
    content.serverLibraryId?.let(LibrarySource::ServerLibrary)
  } else {
    folders.firstOrNull { id.isIn(it) }?.let { LibrarySource.Folder(it.toString()) }
  }
}
