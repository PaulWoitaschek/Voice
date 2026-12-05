package voice.core.scanner.mp4.visitor

import androidx.media3.common.util.ParsableByteArray
import dev.zacsweers.metro.Inject
import voice.core.scanner.mp4.Mp4ChpaterExtractorOutput
import voice.core.scanner.mp4.SampleSizes

// https://developer.apple.com/documentation/quicktime-file-format/sample_size_atom
@Inject
internal class StszVisitor : AtomVisitor {

  override val path: List<String> = listOf("moov", "trak", "mdia", "minf", "stbl", "stsz")

  override fun visit(
    buffer: ParsableByteArray,
    parseOutput: Mp4ChpaterExtractorOutput,
  ) {
    buffer.skipBytes(4) // version and flags
    val uniformSize = buffer.readUnsignedIntToInt()
    val count = buffer.readUnsignedIntToInt()
    if (uniformSize == 0 && count > buffer.bytesLeft() / 4) return
    val sizes =
      if (uniformSize == 0) IntArray(count) { buffer.readUnsignedIntToInt() } else IntArray(0)
    parseOutput.tracks.last().sampleSizes = SampleSizes(count, uniformSize, sizes)
  }
}
