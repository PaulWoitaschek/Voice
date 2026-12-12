package voice.core.audiobookshelf.download

import kotlinx.serialization.Serializable

@Serializable
public enum class DownloadStorage {
  Phone,
  SdCard,
}

public data class DownloadStorageState(
  val chosen: DownloadStorage,
  val sdCardPresent: Boolean,
) {
  val sdCardMissing: Boolean
    get() = chosen == DownloadStorage.SdCard && !sdCardPresent
}
