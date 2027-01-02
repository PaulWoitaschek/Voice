package voice.core.freebooks

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.flow.first
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
import voice.core.data.ChapterId
import voice.core.playback.RssEpisodeUrls
import voice.core.store.Store
import voice.core.store.StoreFactory

// product: a series the list drops keeps its cover and its new episodes
@Serializable
data class StoredAudioSeries(
  val feedUrl: String,
  val coverUrl: String,
  val feedReadAt: Long,
  val guidByUrl: Map<String, String> = emptyMap(),
  val rss: StoredRss? = null,
)

// compat: early test builds stored one layout per feed
@OptIn(ExperimentalSerializationApi::class)
@JsonIgnoreUnknownKeys
@Serializable
data class StoredRss(
  val title: String,
  val urls: Map<String, String>,
  val author: String? = null,
  val serial: Boolean = false,
  val episodes: List<FreeBookChapter> = emptyList(),
  val follows: Set<RssFollow> = emptySet(),
) {
  internal val displayTitle: String
    get() = title.rssSeriesName()

  internal val displayAuthor: String?
    get() = author?.rssLabel()
}

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class, binding = binding<RssEpisodeUrls>())
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class AudioSeriesStore(store: Store<Map<String, StoredAudioSeries>>) :
  Store<Map<String, StoredAudioSeries>> by store, RssEpisodeUrls {

  override suspend fun episodeUrl(id: String): String? {
    val feed = id.removePrefix("rss://").substringBefore('/')
    return data.first()["rss/$feed"]?.rss?.urls?.get(id)
  }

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
  catalogChapters: Set<ChapterId>,
): Map<ChapterId, ChapterId> {
  // guard: some hosts reuse a GUID. Only a unique match can carry the listener's place.
  val previous = guidByUrl.values.groupingBy { it }.eachCount()
  val current = newGuids.entries.groupBy { it.value }
  val canReuse = rss != null || (previous.size == guidByUrl.size && current.size == newGuids.size)
  return buildMap {
    for ((url, guid) in guidByUrl) {
      if (previous[guid] != 1 || (!canReuse && url in newGuids)) continue
      val moved = current[guid]?.singleOrNull()?.key ?: continue
      if (moved !in guidByUrl && ChapterId(moved) !in catalogChapters) {
        put(ChapterId(url), ChapterId(moved))
      }
    }
  }
}
