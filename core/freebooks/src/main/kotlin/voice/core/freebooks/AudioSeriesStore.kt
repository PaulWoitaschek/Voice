package voice.core.freebooks

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.data.ChapterId
import voice.core.store.Store
import voice.core.store.StoreFactory

// product: a series the list drops keeps its cover and its new episodes
@Serializable
data class StoredAudioSeries(
  val feedUrl: String,
  val coverUrl: String,
  val feedReadAt: Long,
  val guidByUrl: Map<String, String> = emptyMap(),
)

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class AudioSeriesStore(store: Store<Map<String, StoredAudioSeries>>) :
  Store<Map<String, StoredAudioSeries>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(String.serializer(), StoredAudioSeries.serializer()),
      defaultValue = emptyMap(),
      fileName = "audioSeries",
    ),
  )
}

internal fun List<FreeBookChapter>.guidByUrl(): Map<String, String> = mapNotNull { episode ->
  episode.guid?.let { episode.url to it }
}
  .toMap()

internal fun StoredAudioSeries.movedEpisodes(
  newGuids: Map<String, String>,
): Map<ChapterId, ChapterId> {
  // guard: some hosts reuse a GUID. Only a unique match can carry the listener's place.
  val previous = guidByUrl.values.groupingBy { it }.eachCount()
  val current = newGuids.entries.groupBy { it.value }
  return buildMap {
    for ((url, guid) in guidByUrl) {
      if (previous[guid] != 1 || url in newGuids) continue
      val moved = current[guid]?.singleOrNull()?.key ?: continue
      if (moved !in guidByUrl) put(ChapterId(url), ChapterId(moved))
    }
  }
}
