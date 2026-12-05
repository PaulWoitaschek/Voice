package voice.core.scanner.mp4

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.ExtractorInput
import java.io.IOException

internal class Mp4Input(
  private val dataSource: DataSource,
  private val uri: Uri,
) {

  private var input: ExtractorInput = open(0)

  val position: Long
    get() = input.position

  fun readFully(
    target: ByteArray,
    offset: Int,
    length: Int,
  ): Boolean = input.readFully(target, offset, length, true)

  // skipFully reads the bytes it skips, and the audio of a book is most of the file
  fun skip(length: Long): Boolean =
    if (length <= MAX_SKIP_BY_READING) {
      input.skipFully(length.toInt(), true)
    } else {
      reopen(input.position + length)
    }

  fun seekTo(position: Long): Boolean =
    if (position == input.position) {
      true
    } else {
      reopen(position)
    }

  private fun reopen(position: Long): Boolean =
    try {
      dataSource.close()
      input = open(position)
      true
    } catch (_: IOException) {
      false
    }

  private fun open(position: Long): ExtractorInput {
    val length = dataSource.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
    return DefaultExtractorInput(dataSource, position, length)
  }

  private companion object {
    const val MAX_SKIP_BY_READING = 256 * 1024L
  }
}
