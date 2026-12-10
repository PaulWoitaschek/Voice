package voice.core.scanner.mp4

import androidx.media3.common.util.ParsableByteArray
import voice.core.data.MarkData

internal class Mp4Boxes {
  val tracks = mutableListOf<Mp4Track>()
  var neroChapters: List<MarkData> = emptyList()

  // format: a chapter reference can also name a track with a picture for each chapter
  fun chapterTrack(): Mp4Track? =
    tracks
      .flatMap { it.chapterTrackIds }
      .firstNotNullOfOrNull { id -> tracks.firstOrNull { it.id == id && !it.isVideo } }
}

internal class Mp4Track {
  var id: Int? = null
  var isVideo = false
  var chapterTrackIds: List<Int> = emptyList()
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

private const val TRACK = "moov/trak"
private const val SAMPLE_TABLE = "$TRACK/mdia/minf/stbl"

// https://developer.apple.com/documentation/quicktime-file-format
internal val boxReaders: Map<String, Mp4Boxes.(ParsableByteArray) -> Unit> =
  mapOf(
    "moov/udta/chpl" to { neroChapters = readChpl(it) },
    "$TRACK/tkhd" to { tracks.last().id = readTkhd(it) },
    "$TRACK/tref/chap" to { tracks.last().chapterTrackIds = readChap(it) },
    "$TRACK/mdia/mdhd" to { tracks.last().timeScale = readMdhd(it) },
    "$TRACK/mdia/hdlr" to { tracks.last().isVideo = readHdlr(it) == "vide" },
    "$SAMPLE_TABLE/stts" to { tracks.last().durations = readStts(it) },
    "$SAMPLE_TABLE/stsc" to { tracks.last().stscEntries = readStsc(it) },
    "$SAMPLE_TABLE/stsz" to { tracks.last().sampleSizes = readStsz(it) },
    "$SAMPLE_TABLE/stco" to { tracks.last().chunkOffsets = readStco(it) },
    "$SAMPLE_TABLE/co64" to { tracks.last().chunkOffsets = readCo64(it) },
  )

internal fun readChpl(box: ParsableByteArray): List<MarkData> {
  val version = box.readUnsignedByte()
  box.skipBytes(if (version == 0) 3 else 7)
  return List(box.readUnsignedByte()) {
    val start = box.readUnsignedLongToLong()
    val name = box.readString(box.readUnsignedByte())
    // format: the start counts in units of 100 ns
    MarkData(startMs = start / 10_000, name = name)
  }
}

private fun readTkhd(box: ParsableByteArray): Int {
  box.skipTimes()
  return box.readUnsignedIntToInt()
}

private fun readMdhd(box: ParsableByteArray): Long {
  box.skipTimes()
  return box.readUnsignedInt()
}

// format: skips the version, the flags, the creation time and the modification time
private fun ParsableByteArray.skipTimes() {
  val version = readUnsignedByte()
  skipBytes(3 + if (version == 0) 8 else 16)
}

private fun readChap(box: ParsableByteArray): List<Int> =
  List(box.bytesLeft() / 4) { box.readUnsignedIntToInt() }

internal fun readHdlr(box: ParsableByteArray): String {
  box.skipBytes(8)
  return box.readString(4)
}

internal fun readStts(box: ParsableByteArray): List<SttsEntry> =
  List(box.readEntryCount(entrySize = 8)) {
    SttsEntry(sampleCount = box.readUnsignedInt(), sampleDuration = box.readUnsignedInt())
  }

private fun readStsc(box: ParsableByteArray): List<StscEntry> =
  List(box.readEntryCount(entrySize = 12)) {
    StscEntry(firstChunk = box.readUnsignedInt(), samplesPerChunk = box.readUnsignedIntToInt())
      .also { box.skipBytes(4) }
  }

private fun readStsz(box: ParsableByteArray): SampleSizes {
  box.skipBytes(4)
  val uniformSize = box.readUnsignedIntToInt()
  val count = box.readUnsignedIntToInt()
  val sizes =
    if (uniformSize == 0) {
      IntArray(count.coerceAtMost(box.bytesLeft() / 4)) { box.readUnsignedIntToInt() }
    } else {
      IntArray(0)
    }
  return SampleSizes(if (uniformSize == 0) sizes.size else count, uniformSize, sizes)
}

private fun readStco(box: ParsableByteArray): List<Long> =
  List(box.readEntryCount(entrySize = 4)) { box.readUnsignedInt() }

private fun readCo64(box: ParsableByteArray): List<Long> =
  List(box.readEntryCount(entrySize = 8)) { box.readUnsignedLongToLong() }

// guard: a corrupt file can name more entries than the box holds
private fun ParsableByteArray.readEntryCount(entrySize: Int): Int {
  skipBytes(4)
  return readUnsignedIntToInt().coerceAtMost(bytesLeft() / entrySize)
}
