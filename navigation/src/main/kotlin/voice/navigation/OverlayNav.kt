package voice.navigation

import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.metadata

object OverlayNav {
  object OverlayKey : NavMetadataKey<Boolean>

  fun overlay() = metadata {
    put(OverlayKey, true)
  }
}
