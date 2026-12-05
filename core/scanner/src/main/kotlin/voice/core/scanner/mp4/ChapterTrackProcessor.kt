package voice.core.scanner.mp4

import dev.zacsweers.metro.Inject
import voice.core.data.MarkData
import voice.core.logging.api.Logger

@Inject
internal class ChapterTrackProcessor {

  operator fun invoke(
    input: Mp4Input,
    trackId: Int,
    output: Mp4ChpaterExtractorOutput,
  ): List<MarkData> {
    val track = output.tracks.firstOrNull { it.id == trackId }
    if (track == null) {
      Logger.w("No track found for the chapter track ID")
      return emptyList()
    }
    val timeScale = track.timeScale
    if (timeScale == null) {
      Logger.w("No time scale found for the chapter track")
      return emptyList()
    }
    val sampleSizes = track.sampleSizes
    if (sampleSizes == null) {
      Logger.w("No sample sizes found for the chapter track")
      return emptyList()
    }

    val sampleDurations =
      track.durations
        .asSequence()
        .flatMap { entry ->
          generateSequence { entry.sampleDuration }
            .take(entry.sampleCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        .iterator()
    val chapters = mutableListOf<MarkData>()
    var position = 0L
    var sampleIndex = 0
    track.chunkOffsets.forEachIndexed { chunkIndex, chunkOffset ->
      var sampleOffset = chunkOffset
      repeat(samplesPerChunk(chunkIndex, track.stscEntries)) {
        if (sampleIndex == sampleSizes.count) {
          return chapters
        }
        val sampleSize = sampleSizes[sampleIndex]
        if (sampleSize >= 2) {
          val name = readName(input, sampleOffset, sampleSize) ?: return chapters
          chapters += MarkData(startMs = position * 1000 / timeScale, name = name)
        }
        if (sampleDurations.hasNext()) {
          position += sampleDurations.next()
        }
        sampleOffset += sampleSize
        sampleIndex++
      }
    }
    return chapters
  }

  // https://developer.apple.com/documentation/quicktime-file-format/text_sample_data
  private fun readName(
    input: Mp4Input,
    offset: Long,
    sampleSize: Int,
  ): String? {
    val length = ByteArray(2)
    if (!input.seekTo(offset) || !input.readFully(length, 0, 2)) return null
    val textLength =
      (((length[0].toInt() and 0xFF) shl 8) or (length[1].toInt() and 0xFF)).coerceAtMost(
        sampleSize - 2,
      )
    val text = ByteArray(textLength)
    if (!input.readFully(text, 0, textLength)) return null
    val bigEndian = text.startsWith(0xFE, 0xFF)
    val littleEndian = text.startsWith(0xFF, 0xFE)
    return when {
      bigEndian -> String(text, 2, text.size - 2, Charsets.UTF_16BE)
      littleEndian -> String(text, 2, text.size - 2, Charsets.UTF_16LE)
      else -> String(text, Charsets.UTF_8)
    }
  }

  private fun ByteArray.startsWith(
    first: Int,
    second: Int,
  ): Boolean = size >= 2 && this[0] == first.toByte() && this[1] == second.toByte()

  private fun samplesPerChunk(
    chunkIndex: Int,
    stscEntries: List<StscEntry>,
  ): Int {
    return stscEntries.lastOrNull { it.firstChunk <= chunkIndex + 1 }?.samplesPerChunk ?: 1
  }
}
