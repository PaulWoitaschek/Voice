package voice.core.freebooks

import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.datastore.VoiceDataStoreFactory

// product: a series the list drops keeps its cover and its new episodes
@Serializable
data class StoredAudioSeries(
  val feedUrl: String,
  val coverUrl: String,
  val feedReadAt: Long,
)

@SingleIn(AppScope::class)
class AudioSeriesStore(store: DataStore<Map<String, StoredAudioSeries>>) :
  DataStore<Map<String, StoredAudioSeries>> by store {

  @Inject
  constructor(
    factory: VoiceDataStoreFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(String.serializer(), StoredAudioSeries.serializer()),
      defaultValue = emptyMap(),
      fileName = "audioSeries",
    ),
  )
}
