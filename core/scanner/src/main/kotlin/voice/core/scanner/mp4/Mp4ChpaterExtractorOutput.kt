package voice.core.scanner.mp4

import voice.core.data.MarkData

internal data class Mp4ChpaterExtractorOutput(
  val tracks: MutableList<Mp4Track> = mutableListOf(),
  var chplChapters: List<MarkData> = emptyList(),
  var chapterTrackId: Int? = null,
)

internal class Mp4Track {
  var id: Int? = null
  var timeScale: Long? = null
  var durations: List<SttsEntry> = emptyList()
  var stscEntries: List<StscEntry> = emptyList()
  var chunkOffsets: List<Long> = emptyList()
  var sampleSizes: SampleSizes? = null
}

internal class SampleSizes(
  val count: Int,
  private val uniformSize: Int,
  private val sizes: IntArray,
) {
  operator fun get(index: Int): Int = if (uniformSize != 0) uniformSize else sizes[index]
}

internal data class SttsEntry(
  val sampleCount: Long,
  val sampleDuration: Long,
)

internal data class StscEntry(
  val firstChunk: Long,
  val samplesPerChunk: Int,
)
