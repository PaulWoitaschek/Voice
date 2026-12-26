package voice.core.data.folders

import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

public class AudiobookFoldersStore(
  private val data: (FolderType) -> Flow<Set<Uri>>,
  private val update: suspend (FolderType, suspend (Set<Uri>) -> Set<Uri>) -> Set<Uri>,
) {
  public val all: Flow<Map<FolderType, Set<Uri>>> =
    combine(FolderType.entries.map { type -> data(type).map { type to it } }) { it.toMap() }

  public suspend fun add(uri: Uri, type: FolderType) {
    val _ = update(type) { it + uri }
    // order: add the new type first so a scan during the move never misses the books.
    FolderType.entries.filter { it != type }.forEach { remove(uri, it) }
  }

  public suspend fun remove(uri: Uri, type: FolderType) {
    val _ = update(type) { it - uri }
  }

  public suspend fun hasAnyFolders(): Boolean =
    FolderType.entries.any { data(it).first().isNotEmpty() }
}
