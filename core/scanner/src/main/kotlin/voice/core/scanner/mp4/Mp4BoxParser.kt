package voice.core.scanner.mp4

import androidx.media3.common.util.ParsableByteArray
import androidx.media3.container.Mp4Box
import dev.zacsweers.metro.Inject
import voice.core.scanner.mp4.visitor.ChapVisitor
import voice.core.scanner.mp4.visitor.ChplVisitor
import voice.core.scanner.mp4.visitor.Co64Visitor
import voice.core.scanner.mp4.visitor.MdhdVisitor
import voice.core.scanner.mp4.visitor.StcoVisitor
import voice.core.scanner.mp4.visitor.StscVisitor
import voice.core.scanner.mp4.visitor.StszVisitor
import voice.core.scanner.mp4.visitor.SttsVisitor
import voice.core.scanner.mp4.visitor.TkhdVisitor

@Inject
internal class Mp4BoxParser(
  stscVisitor: StscVisitor,
  mdhdVisitor: MdhdVisitor,
  sttsVisitor: SttsVisitor,
  stcoVisitor: StcoVisitor,
  co64Visitor: Co64Visitor,
  stszVisitor: StszVisitor,
  tkhdVisitor: TkhdVisitor,
  chplVisitor: ChplVisitor,
  chapVisitor: ChapVisitor,
) {

  private val visitors =
    listOf(
      stscVisitor,
      mdhdVisitor,
      sttsVisitor,
      stcoVisitor,
      co64Visitor,
      stszVisitor,
      tkhdVisitor,
      chplVisitor,
      chapVisitor,
    )
  private val visitorByPath = visitors.associateBy { it.path }

  operator fun invoke(input: Mp4Input): Mp4ChpaterExtractorOutput {
    val scratch = ParsableByteArray(Mp4Box.LONG_HEADER_SIZE)
    val parseOutput = Mp4ChpaterExtractorOutput()
    parseBoxes(
      input = input,
      path = emptyList(),
      parentEnd = Long.MAX_VALUE,
      scratch = scratch,
      parseOutput = parseOutput,
    )
    return parseOutput
  }

  private fun parseBoxes(
    input: Mp4Input,
    path: List<String>,
    parentEnd: Long,
    scratch: ParsableByteArray,
    parseOutput: Mp4ChpaterExtractorOutput,
  ) {
    while (input.position < parentEnd) {
      scratch.reset(Mp4Box.HEADER_SIZE)
      if (!input.readFully(scratch.data, 0, Mp4Box.HEADER_SIZE)) {
        return
      }
      var atomSize = scratch.readUnsignedInt()
      val atomType = scratch.readString(4)
      var headerSize = Mp4Box.HEADER_SIZE
      if (atomSize == 1L) {
        if (
          !input.readFully(
            scratch.data,
            Mp4Box.HEADER_SIZE,
            Mp4Box.LONG_HEADER_SIZE - Mp4Box.HEADER_SIZE,
          )
        ) {
          return
        }
        scratch.setPosition(Mp4Box.HEADER_SIZE)
        atomSize = scratch.readUnsignedLongToLong()
        headerSize = Mp4Box.LONG_HEADER_SIZE
      }
      // a size of 0 means the box is the rest of the file
      if (atomSize < headerSize) {
        return
      }

      val payloadSize = atomSize - headerSize
      val payloadEnd = input.position + payloadSize
      val currentPath = path + atomType
      val visitor = visitorByPath[currentPath]
      when {
        // a fragmented file has no chapter track, and each fragment would cost a seek
        currentPath == FRAGMENT_PATH -> return
        visitor != null -> {
          // the tables of a long audio track have millions of entries, the chapter track is small
          if (payloadSize <= MAX_PAYLOAD_SIZE) {
            scratch.reset(payloadSize.toInt())
            if (!input.readFully(scratch.data, 0, payloadSize.toInt())) {
              return
            }
            visitor.visit(scratch, parseOutput)
            if (parseOutput.chplChapters.isNotEmpty()) {
              return
            }
          }
        }
        visitors.any { it.path.startsWith(currentPath) } -> {
          if (currentPath == TRACK_PATH) {
            parseOutput.tracks += Mp4Track()
          }
          parseBoxes(
            input = input,
            path = currentPath,
            parentEnd = payloadEnd,
            scratch = scratch,
            parseOutput = parseOutput,
          )
          if (parseOutput.chplChapters.isNotEmpty()) {
            return
          }
        }
      }

      if (input.position < payloadEnd) {
        if (!input.skip(payloadEnd - input.position)) {
          return
        }
      }
    }
  }

  private fun List<String>.startsWith(other: List<String>): Boolean {
    return take(other.size) == other
  }

  private companion object {
    val TRACK_PATH = listOf("moov", "trak")
    val FRAGMENT_PATH = listOf("moof")
    const val MAX_PAYLOAD_SIZE = 1024 * 1024
  }
}
