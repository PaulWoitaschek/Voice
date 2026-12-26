package voice.core.settings

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface LibrarySource {

  @Serializable @SerialName("folder") data class Folder(val uri: String) : LibrarySource

  @Serializable
  @SerialName("serverLibrary")
  data class ServerLibrary(val id: String) : LibrarySource
}
