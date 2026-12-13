package voice.core.scanner

import android.content.Context
import android.net.Uri
import androidx.media3.common.FileTypes
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.extractor.metadata.flac.PictureFrame
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.inspector.MetadataRetriever
import dev.zacsweers.metro.Inject
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withTimeout
import voice.core.logging.api.Logger
import voice.core.scanner.matroska.MatroskaCoverExtractor

@Inject
internal class CoverExtractor(
  private val context: Context,
  private val matroskaCoverExtractor: MatroskaCoverExtractor,
) {

  suspend fun extractCover(
    input: Uri,
    outputFile: File,
  ): Boolean? =
    try {
      extract(input, outputFile)
    } catch (e: IOException) {
      // platform: writing the cover fails when the device is out of space, so try again on a
      // later scan
      Logger.w(e, "Can't save the embedded cover")
      null
    }

  private suspend fun extract(
    input: Uri,
    outputFile: File,
  ): Boolean? {
    val fileType = FileTypes.inferFileTypeFromUri(input)
    val extension =
      (input.path ?: "").substringAfterLast(delimiter = ".", missingDelimiterValue = "").lowercase()
    if (fileType == FileTypes.MATROSKA || extension == "mka" || extension == "mkv") {
      return matroskaCoverExtractor.extract(input, outputFile)
    }

    val trackGroups = retrieveMetadata(input) ?: return null

    repeat(trackGroups.length) { trackGroupIndex ->
      val trackGroup = trackGroups[trackGroupIndex]
      repeat(trackGroup.length) { formatIndex ->
        val format = trackGroup.getFormat(formatIndex)
        val metadata = format.metadata
        if (metadata != null) {
          repeat(metadata.length()) { metadataIndex ->
            when (val entry = metadata.get(metadataIndex)) {
              is ApicFrame -> {
                outputFile.outputStream().use { output ->
                  output.write(entry.pictureData)
                }
                return true
              }
              is PictureFrame -> {
                outputFile.outputStream().use { output ->
                  output.write(entry.pictureData)
                }
                return true
              }
            }
          }
        }
      }
    }
    return false
  }

  private suspend fun retrieveMetadata(uri: Uri): TrackGroupArray? {
    return try {
      MetadataRetriever.Builder(context, MediaItem.fromUri(uri)).build().use {
        withTimeout(metadataRetrievalTimeout) { it.retrieveTrackGroups().await() }
      }
    } catch (e: Exception) {
      if (e is CancellationException) currentCoroutineContext().ensureActive()
      Logger.w(e, "Can't read the embedded cover")
      null
    }
  }
}
