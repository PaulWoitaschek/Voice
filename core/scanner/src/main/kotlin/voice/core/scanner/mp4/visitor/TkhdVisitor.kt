package voice.core.scanner.mp4.visitor

import androidx.media3.common.util.ParsableByteArray
import dev.zacsweers.metro.Inject
import voice.core.scanner.mp4.Mp4ChpaterExtractorOutput

// https://developer.apple.com/documentation/quicktime-file-format/track_header_atom
@Inject
internal class TkhdVisitor : AtomVisitor {

  override val path: List<String> = listOf("moov", "trak", "tkhd")

  override fun visit(
    buffer: ParsableByteArray,
    parseOutput: Mp4ChpaterExtractorOutput,
  ) {
    val version = buffer.readUnsignedByte()
    val timeSize = if (version == 0) 4 else 8
    buffer.skipBytes(3 + 2 * timeSize) // flags, creation time, modification time
    parseOutput.tracks.last().id = buffer.readUnsignedIntToInt()
  }
}
