package voice.core.scanner.mp4

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.container.Mp4Box
import androidx.media3.datasource.DefaultDataSource
import dev.zacsweers.metro.Inject
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import voice.core.data.MarkData
import voice.core.logging.api.Logger

@Inject
internal class Mp4ChapterExtractor(private val context: Context) {

  suspend fun extractChapters(uri: Uri): List<MarkData> =
    withContext(Dispatchers.IO) {
      val dataSource = DefaultDataSource.Factory(context).createDataSource()
      try {
        val input = Mp4Input(dataSource, uri)
        val boxes = readBoxes(input)
        boxes.neroChapters.ifEmpty {
          boxes.chapterTrack()?.let { readChapterTrack(input, it) }.orEmpty()
        }
      } catch (e: Exception) {
        Logger.w(e, "Failed to extract MP4 chapters")
        emptyList()
      } finally {
        try {
          dataSource.close()
        } catch (_: IOException) {}
      }
    }

  internal fun readBoxes(input: Mp4Input): Mp4Boxes =
    Mp4Boxes().also {
      val _ = readBoxes(input, parentPath = null, end = Long.MAX_VALUE, boxes = it)
    }

  /** Returns false when there is nothing more to read. */
  private fun readBoxes(
    input: Mp4Input,
    parentPath: String?,
    end: Long,
    boxes: Mp4Boxes,
  ): Boolean {
    val header = ParsableByteArray(Mp4Box.LONG_HEADER_SIZE)
    while (input.position < end) {
      header.setPosition(0)
      if (!input.readFully(header.data, 0, Mp4Box.HEADER_SIZE)) return false
      var size = header.readUnsignedInt()
      val type = header.readString(4)
      var headerSize = Mp4Box.HEADER_SIZE
      if (size == 1L) {
        if (!input.readFully(header.data, Mp4Box.HEADER_SIZE, 8)) return false
        size = header.readUnsignedLongToLong()
        headerSize = Mp4Box.LONG_HEADER_SIZE
      }
      // a size of 0 means the box is the rest of its parent
      if (size < headerSize) return true

      val payloadSize = size - headerSize
      val payloadEnd = input.position + payloadSize
      val path = if (parentPath == null) type else "$parentPath/$type"
      val reader = boxReaders[path]
      when {
        // a fragmented file has no chapter track, and each fragment would cost a seek
        path == "moof" -> return false
        // the tables of a long audio track have millions of entries, the chapter track is small
        reader != null && payloadSize <= MAX_PAYLOAD_SIZE -> {
          val payload = ParsableByteArray(payloadSize.toInt())
          if (!input.readFully(payload.data, 0, payloadSize.toInt())) return false
          boxes.reader(payload)
          if (boxes.neroChapters.isNotEmpty()) return false
        }
        reader == null && boxReaders.keys.any { it.startsWith("$path/") } -> {
          if (path == "moov/trak") boxes.tracks += Mp4Track()
          if (!readBoxes(input, path, payloadEnd, boxes)) return false
        }
      }
      if (input.position < payloadEnd && !input.skip(payloadEnd - input.position)) return false
    }
    return true
  }

  private fun readChapterTrack(
    input: Mp4Input,
    track: Mp4Track,
  ): List<MarkData> {
    val timeScale = track.timeScale ?: return emptyList()
    val sampleSizes = track.sampleSizes ?: return emptyList()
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
      val samplesInChunk =
        track.stscEntries.lastOrNull { it.firstChunk <= chunkIndex + 1 }?.samplesPerChunk ?: 1
      repeat(samplesInChunk) {
        if (sampleIndex == sampleSizes.count) return chapters
        val sampleSize = sampleSizes[sampleIndex]
        if (sampleSize >= 2) {
          val name = readChapterName(input, sampleOffset, sampleSize) ?: return chapters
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
  private fun readChapterName(
    input: Mp4Input,
    offset: Long,
    sampleSize: Int,
  ): String? {
    val length = ParsableByteArray(2)
    if (!input.seekTo(offset) || !input.readFully(length.data, 0, 2)) return null
    val text = ByteArray(length.readUnsignedShort().coerceAtMost(sampleSize - 2))
    if (!input.readFully(text, 0, text.size)) return null
    val byteOrderMark = if (text.size >= 2) ParsableByteArray(text).readUnsignedShort() else 0
    return when (byteOrderMark) {
      0xFEFF -> String(text, 2, text.size - 2, Charsets.UTF_16BE)
      0xFFFE -> String(text, 2, text.size - 2, Charsets.UTF_16LE)
      else -> String(text, Charsets.UTF_8)
    }
  }

  private companion object {
    const val MAX_PAYLOAD_SIZE = 1024 * 1024
  }
}
