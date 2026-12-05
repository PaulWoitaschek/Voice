package voice.core.scanner.mp4.visitor

import androidx.media3.common.util.ParsableByteArray
import dev.zacsweers.metro.Inject
import voice.core.scanner.mp4.Mp4ChpaterExtractorOutput

// https://developer.apple.com/documentation/quicktime-file-format/64-bit_chunk_offset_atom
@Inject
internal class Co64Visitor : AtomVisitor {

  override val path: List<String> = listOf("moov", "trak", "mdia", "minf", "stbl", "co64")

  override fun visit(
    buffer: ParsableByteArray,
    parseOutput: Mp4ChpaterExtractorOutput,
  ) {
    buffer.skipBytes(4) // version and flags
    val numberOfEntries = buffer.readUnsignedIntToInt().coerceAtMost(buffer.bytesLeft() / 8)
    parseOutput.tracks.last().chunkOffsets =
      (0 until numberOfEntries).map { buffer.readUnsignedLongToLong() }
  }
}
