package voice.core.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

class CoverSeedColorsStore(
  val data: Flow<Map<String, Int>>,
  private val update: Update<Map<String, Int>>,
) {
  suspend fun put(cover: String, argb: Int) {
    val _ = update { it + (cover to argb) }
  }

  suspend fun retain(coverExists: (String) -> Boolean) {
    val _ = update { it.filterKeys(coverExists) }
  }
}

// product: a series the list drops keeps its cover and its new episodes
@Serializable
data class StoredAudioSeries(
  val feedUrl: String,
  val coverUrl: String,
  val feedReadAt: Long,
  val guidByUrl: Map<String, String> = emptyMap(),
)

class AudioSeriesStore(
  val data: Flow<Map<String, StoredAudioSeries>>,
  private val update: Update<Map<String, StoredAudioSeries>>,
) {
  suspend fun put(identifier: String, series: StoredAudioSeries) {
    val _ = update { it + (identifier to series) }
  }

  suspend fun updateGuidsIfUnchanged(
    identifier: String,
    series: StoredAudioSeries,
    guids: Map<String, String>,
  ) {
    val _ = update { all ->
      if (all[identifier] == series) all + (identifier to series.copy(guidByUrl = guids)) else all
    }
  }
}
