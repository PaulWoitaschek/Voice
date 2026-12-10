package voice.core.scanner.mp4

import android.net.Uri
import androidx.media3.datasource.DefaultDataSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import voice.core.data.MarkData

@RunWith(AndroidJUnit4::class)
internal class Mp4ChapterExtractorTest {

  @Rule @JvmField val tempFolder = TemporaryFolder()

  private val extractor = Mp4ChapterExtractor(ApplicationProvider.getApplicationContext())

  private val chapters =
    listOf(
      MarkData(startMs = 0, name = "AAAAAAAAAAAA"),
      MarkData(startMs = 4000, name = "BBBBBBBBBBBB"),
      MarkData(startMs = 9000, name = "CCCCCCCCCCCC"),
    )

  private val cyrillicChapters =
    listOf(
      MarkData(startMs = 0, name = "Вступ"),
      MarkData(startMs = 4000, name = "Глава"),
      MarkData(startMs = 9000, name = "Конец"),
    )

  private fun resource(name: String) = File(javaClass.classLoader!!.getResource(name)!!.file)

  private fun extract(file: File): List<MarkData> = runBlocking {
    extractor.extractChapters(Uri.fromFile(file))
  }

  @Test
  fun `m4b with all chapters of the chapter track in one chunk`() {
    assertEquals(chapters, extract(resource("chapter_track_one_chunk.m4b")))
  }

  @Test
  fun `m4b with chapter names in UTF-8`() {
    assertEquals(
      listOf(
        MarkData(startMs = 0, name = "Начало"),
        MarkData(startMs = 4000, name = "Вторая"),
        MarkData(startMs = 9000, name = "Третья"),
      ),
      extract(resource("chapter_track_utf8.m4b")),
    )
  }

  @Test
  fun `m4b with chapter names in UTF-16 big endian`() {
    assertEquals(cyrillicChapters, extract(resource("chapter_track_utf16_be.m4b")))
  }

  @Test
  fun `m4b with chapter names in UTF-16 little endian`() {
    assertEquals(cyrillicChapters, extract(resource("chapter_track_utf16_le.m4b")))
  }

  @Test
  fun `m4b whose chapter track id is not its position`() {
    assertEquals(chapters, extract(resource("chapter_track_other_id.m4b")))
  }

  @Test
  fun `m4b with Nero chapters of version 0`() {
    assertEquals(
      listOf(
        MarkData(startMs = 0, name = "aaaaaaaaaaaa"),
        MarkData(startMs = 4000, name = "bbbbbbbbbbbb"),
        MarkData(startMs = 9000, name = "cccccccccccc"),
      ),
      extract(resource("chpl_version_0.m4b")),
    )
  }

  @Test
  fun `m4b with 64 bit chunk offsets`() {
    assertEquals(chapters, extract(resource("chapter_track_co64.m4b")))
  }

  @Test
  fun `m4b with more than 2 GB of audio before the chapters`() {
    val source = resource("chapter_track_one_chunk.m4b").readBytes()
    val audioEnd = source.indexOf("moov") - 4
    val padding = 3L * 1024 * 1024 * 1024
    val file = tempFolder.newFile("big.m4b")
    // format: a sparse file: the free and mdat headers become one mdat header with a 64 bit size
    RandomAccessFile(file, "rw").use { output ->
      output.write(source, 0, 28)
      output.writeInt(1)
      output.write("mdat".toByteArray())
      output.writeLong(audioEnd - 28 + padding)
      output.write(source, 44, audioEnd - 44)
      output.seek(audioEnd + padding)
      output.write(source, audioEnd, source.size - audioEnd)
    }

    assertEquals(chapters, extract(file))
  }

  // format: both files come from the test data of androidx/media, under the Apache License 2.0
  private val media3Chapters =
    listOf(
      MarkData(startMs = 0, name = "Chapter 1"),
      MarkData(startMs = 201, name = "Chapter 2"),
      MarkData(startMs = 800, name = "Chapter 3"),
    )

  @Test
  fun `mp4 of media3 with Nero and QuickTime chapters`() {
    assertEquals(media3Chapters, extract(resource("media3_chapters.mp4")))
  }

  @Test
  fun `mp4 of media3 with Nero chapters only`() {
    assertEquals(media3Chapters, extract(resource("media3_nero_chapters_only.mp4")))
  }

  @Test
  fun `m4b that ends in the middle of a box`() {
    val file = tempFolder.newFile("cut.m4b")
    file.writeBytes(resource("chapter_track_one_chunk.m4b").readBytes() + ByteArray(4))

    assertEquals(chapters, extract(file))
  }

  @Test
  fun `the sample sizes of a long audio track stay unloaded`() {
    val dataSource =
      DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()).createDataSource()
    val boxes =
      extractor.readBoxes(Mp4Input(dataSource, Uri.fromFile(resource("chapter_track_id.m4b"))))
    dataSource.close()

    assertEquals(listOf(null, 108), boxes.tracks.map { it.sampleSizes?.count })
  }

  private fun ByteArray.indexOf(type: String): Int {
    val bytes = type.toByteArray()
    return indices.first { index -> bytes.indices.all { this[index + it] == bytes[it] } }
  }
}
