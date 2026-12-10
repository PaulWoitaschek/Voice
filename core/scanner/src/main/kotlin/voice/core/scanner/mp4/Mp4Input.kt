package voice.core.scanner.mp4

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.ExtractorInput
import java.io.EOFException
import java.io.IOException

internal class Mp4Input(
  private val dataSource: DataSource,
  private val uri: Uri,
) {

  private var input: ExtractorInput = open(0)
  private var isOpen = true

  val position: Long
    get() = input.position

  // guard: a file can end in the middle of a box
  fun readFully(
    target: ByteArray,
    offset: Int,
    length: Int,
  ): Boolean =
    try {
      input.readFully(target, offset, length, true)
    } catch (_: EOFException) {
      false
    }

  // perf: skipFully reads the bytes it skips, and the audio of a book is most of the file
  fun skip(length: Long): Boolean =
    if (length <= MAX_SKIP_BY_READING) {
      try {
        input.skipFully(length.toInt(), true)
      } catch (_: EOFException) {
        false
      }
    } else {
      reopen(input.position + length)
    }

  fun seekTo(position: Long): Boolean = (isOpen && position == input.position) || reopen(position)

  private fun reopen(position: Long): Boolean {
    isOpen =
      try {
        dataSource.close()
        input = open(position)
        true
      } catch (_: IOException) {
        false
      }
    return isOpen
  }

  private fun open(position: Long): ExtractorInput {
    val length = dataSource.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
    return DefaultExtractorInput(dataSource, position, length)
  }

  private companion object {
    const val MAX_SKIP_BY_READING = 256 * 1024L
  }
}
