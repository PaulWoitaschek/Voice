package voice.core.settings

import kotlinx.serialization.Serializable

@Serializable
enum class GridMode {
  LIST,
  GRID,
  FOLLOW_DEVICE,
}
