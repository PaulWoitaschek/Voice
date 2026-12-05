package voice.core.scanner.mp4

import androidx.media3.common.util.ParsableByteArray
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals

internal class Mp4BoxesTest {

  @Test
  fun `keeps sample durations compact`() {
    val stts =
      ByteBuffer.allocate(16).putInt(0).putInt(1).putInt(3_000_000_000.toInt()).putInt(1024).array()

    assertEquals(
      listOf(SttsEntry(sampleCount = 3_000_000_000, sampleDuration = 1024)),
      readStts(ParsableByteArray(stts)),
    )
  }

  @Test
  fun `the chapter track is the first referenced track that is not a picture track`() {
    val audio =
      Mp4Track().apply {
        id = 1
        chapterTrackIds = listOf(2, 3)
      }
    val pictures =
      Mp4Track().apply {
        id = 2
        isVideo = true
      }
    val names = Mp4Track().apply { id = 3 }
    val boxes = Mp4Boxes().apply { tracks += listOf(audio, pictures, names) }

    assertEquals(names, boxes.chapterTrack())
  }

  @Test
  fun `reads the kind of a track`() {
    val hdlr = ByteBuffer.allocate(12).putInt(0).put("mhlr".toByteArray()).put("vide".toByteArray())

    assertEquals("vide", readHdlr(ParsableByteArray(hdlr.array())))
  }
}
