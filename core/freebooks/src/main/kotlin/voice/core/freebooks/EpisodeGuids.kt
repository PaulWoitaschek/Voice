package voice.core.freebooks

import voice.core.data.ChapterId
import voice.core.settings.StoredAudioSeries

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
