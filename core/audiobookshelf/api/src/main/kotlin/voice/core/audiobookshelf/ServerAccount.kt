package voice.core.audiobookshelf

import kotlinx.coroutines.flow.Flow

interface ServerAccount {

  val connection: Flow<AudiobookshelfConnection?>

  val serverName: Flow<String?>

  suspend fun isConnected(): Boolean

  suspend fun libraries(): LibrariesPreview?

  suspend fun setLibraries(libraryIds: List<String>)

  suspend fun signOut()
}

data class AudiobookshelfConnection(
  val serverName: String,
  val username: String,
  val libraryIds: List<String>,
  val needsLogin: Boolean,
)
