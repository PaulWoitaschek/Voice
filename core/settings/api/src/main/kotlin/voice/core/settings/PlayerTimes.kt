package voice.core.settings

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Immutable
@Serializable
data class PlayerTimes(
  val bookTimeListened: Boolean = false,
  val bookRealTimeLeft: Boolean = false,
  val seekBarLength: Boolean = false,
)
