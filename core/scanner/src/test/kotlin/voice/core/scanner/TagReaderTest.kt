package voice.core.scanner

import androidx.media3.common.Metadata.Entry
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.Id3Decoder
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.nio.ByteBuffer
import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import voice.core.data.MarkData

internal class TagReaderTest {

  @Test
  fun `opus chapters use the start of each time range`() {
    val builder = Metadata.Builder(fileName = "book.opus")
    builder.read(VorbisComment("CHAPTER000", "00:00:00.000-->00:01:20.125"))
    builder.read(VorbisComment("CHAPTER000NAME", "Intro"))
    builder.read(VorbisComment("CHAPTER001", "00:01:20.125 --> 00:03:00.000"))
    builder.read(VorbisComment("CHAPTER001NAME", "Part one"))
    builder.read(VorbisComment("CHAPTER002", "invalid-->00:04:00.000"))
    builder.read(VorbisComment("CHAPTER002NAME", "Invalid"))

    assertEquals(
      expected = listOf(MarkData(0, "Intro"), MarkData(80_125, "Part one")),
      actual = builder.build(4.minutes).chapters,
    )
  }

  @Test
  fun `m4b movement`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual = seriesAndPart(text("MVNM", "The Stormlight Archive"), text("MVIN", "2")),
    )
  }

  @Test
  fun `m4b custom fields`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual =
        seriesAndPart(
          InternalFrame("com.apple.iTunes", "SERIES", "The Stormlight Archive"),
          InternalFrame("com.apple.iTunes", "SERIES-PART", "2"),
        ),
    )
  }

  @Test
  fun `m4b tv show`() {
    assertEquals(
      expected = "Die drei ???" to null,
      actual = seriesAndPart(text("TVSHOW", "Die drei ???")),
    )
  }

  @Test
  fun `m4b metadata keys`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual = seriesAndPart(mdta("series", "The Stormlight Archive"), mdta("series-part", "2")),
    )
  }

  @Test
  fun `m4b metadata keys that aren't text are skipped`() {
    assertEquals(
      expected = "The Stormlight Archive" to null,
      actual =
        seriesAndPart(
          mdta("series", "The Stormlight Archive"),
          MdtaMetadataEntry(
            "series-part",
            byteArrayOf(0, 0, 0, 2),
            MdtaMetadataEntry.TYPE_INDICATOR_INT32,
          ),
        ),
    )
  }

  @Test
  fun `mp3 movement frames`() {
    assertEquals(
      expected = "Discworld" to "3",
      actual =
        seriesAndPart(
          BinaryFrame("MVNM", byteArrayOf(3) + "Discworld\u0000".toByteArray(Charsets.UTF_8)),
          BinaryFrame("MVIN", byteArrayOf(0) + "3/41".toByteArray(Charsets.ISO_8859_1)),
        ),
    )
  }

  @Test
  fun `mp3 movement frame in utf-16`() {
    val littleEndianWithBom =
      byteArrayOf(1, 0xFF.toByte(), 0xFE.toByte()) +
        "Discworld\u0000".toByteArray(Charsets.UTF_16LE)
    assertEquals(
      expected = "Discworld" to null,
      actual = seriesAndPart(BinaryFrame("MVNM", littleEndianWithBom)),
    )
  }

  @Test
  fun `mp3 custom fields`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual = seriesAndPart(txxx("SERIES", "The Stormlight Archive"), txxx("SERIES-PART", "2")),
    )
  }

  @Test
  fun `vorbis comments in any case`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual =
        seriesAndPart(
          VorbisComment("Series", "The Stormlight Archive"),
          VorbisComment("series-part", "2"),
        ),
    )
    assertEquals(
      expected = "Discworld" to "3",
      actual =
        seriesAndPart(VorbisComment("MOVEMENTNAME", "Discworld"), VorbisComment("MOVEMENT", "3")),
    )
  }

  @Test
  fun `grouping with a part`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual = seriesAndPart(text("TIT1", "The Stormlight Archive #2; Cosmere #4")),
    )
    assertEquals(
      expected = "The Stormlight Archive" to "2.5",
      actual =
        seriesAndPart(
          BinaryFrame("GRP1", byteArrayOf(3) + "The Stormlight Archive #2.5".toByteArray()),
        ),
    )
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual = seriesAndPart(VorbisComment("GROUPING", "The Stormlight Archive #2")),
    )
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual = seriesAndPart(text("TIT1", "Cosmere; The Stormlight Archive #2")),
    )
  }

  @Test
  fun `the mp3 grouping wins over the work`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual =
        seriesAndPart(
          text("TIT1", "Cosmere #4"),
          BinaryFrame("GRP1", byteArrayOf(3) + "The Stormlight Archive #2".toByteArray()),
        ),
    )
  }

  @Test
  fun `grouping without a part is no series`() {
    assertEquals(expected = null to null, actual = seriesAndPart(text("TIT1", "Fantasy")))
  }

  @Test
  fun `series tag wins over show, movement and grouping`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual =
        seriesAndPart(
          text("TIT1", "Cosmere #4"),
          text("MVNM", "Cosmere"),
          text("MVIN", "4"),
          text("TVSHOW", "Brandon Sanderson"),
          txxx("SERIES", "The Stormlight Archive"),
          txxx("SERIES-PART", "2"),
        ),
    )
  }

  @Test
  fun `a series doesn't take the part of another one`() {
    assertEquals(
      expected = "The Stormlight Archive" to null,
      actual =
        seriesAndPart(
          txxx("SERIES", "The Stormlight Archive"),
          text("MVNM", "Cosmere"),
          text("MVIN", "4"),
        ),
    )
  }

  @Test
  fun `a part without a series is dropped`() {
    assertEquals(expected = null to null, actual = seriesAndPart(VorbisComment("MOVEMENT", "2")))
  }

  @Test
  fun `several series in one tag`() {
    assertEquals(
      expected = "The Stormlight Archive" to "2",
      actual =
        seriesAndPart(
          txxx("SERIES", "The Stormlight Archive; Cosmere"),
          txxx("SERIES-PART", "2; 4"),
        ),
    )
  }

  @Test
  fun `only the movement loses its count`() {
    assertEquals(
      expected = "Die drei ???" to "S01/E05",
      actual = seriesAndPart(text("TVSHOW", "Die drei ???"), txxx("EPISODE_ID", "S01/E05")),
    )
  }

  @Test
  fun `show wins over movement`() {
    assertEquals(
      expected = "Die drei ???" to "63",
      actual =
        seriesAndPart(
          text("MVNM", "Hörspiele"),
          text("TVSHOW", "Die drei ???"),
          txxx("EPISODE_ID", "63"),
        ),
    )
  }

  @Test
  fun `blank tags don't count`() {
    assertEquals(
      expected = "Discworld" to "3",
      actual =
        seriesAndPart(
          txxx("SERIES", " "),
          txxx("SERIES-PART", ""),
          text("MVNM", " Discworld "),
          text("MVIN", "3"),
        ),
    )
  }

  @Test
  fun `blank mp3 title album and artist count as missing`() {
    for (blank in listOf("", "  ")) {
      val metadata =
        id3(
          textFrame("TIT2", 0, blank, Charsets.US_ASCII),
          textFrame("TALB", 0, blank, Charsets.US_ASCII),
          textFrame("TPE1", 0, blank, Charsets.US_ASCII),
        )
      assertNull(metadata.title)
      assertNull(metadata.album)
      assertNull(metadata.artist)
    }
  }

  @Test
  fun `mp3 title in utf-8 marked as latin-1`() {
    assertEquals(
      expected = "Где мои банан? Том 4",
      actual = id3(textFrame("TIT2", 0, "Где мои банан? Том 4", Charsets.UTF_8)).title,
    )
  }

  @Test
  fun `mp3 title in windows-1251 marked as latin-1`() {
    listOf(
        "Где мои банан? Том 4",
        "Warhammer 40000. Ересь Хоруса",
        "Stephen King - Оно",
        "Київ",
      )
      .forEach { title ->
        assertEquals(
          expected = title,
          actual = id3(textFrame("TIT2", 0, title, windows1251)).title,
        )
      }
  }

  @Test
  fun `mp3 author in utf-8 marked as latin-1`() {
    assertEquals(
      expected = "Лев Толстой",
      actual = id3(textFrame("TPE1", 0, "Лев Толстой", Charsets.UTF_8)).artist,
    )
  }

  @Test
  fun `mp3 author in windows-1251 marked as latin-1`() {
    assertEquals(
      expected = "Лев Толстой",
      actual = id3(textFrame("TPE1", 0, "Лев Толстой", windows1251)).artist,
    )
  }

  @Test
  fun `mp3 chapter name in utf-8 marked as latin-1`() {
    assertEquals(
      expected = listOf(MarkData(startMs = 0, name = "Глава 1")),
      actual = id3(chapterFrame(textFrame("TIT2", 0, "Глава 1", Charsets.UTF_8))).chapters,
    )
  }

  @Test
  fun `mp3 chapter name in windows-1251 marked as latin-1`() {
    assertEquals(
      expected = listOf(MarkData(startMs = 0, name = "Глава 1")),
      actual = id3(chapterFrame(textFrame("TIT2", 0, "Глава 1", windows1251))).chapters,
    )
  }

  @Test
  fun `mp3 movement frame in utf-8 marked as latin-1`() {
    val metadata =
      id3(
        textFrame("MVNM", 0, "Война и мир", Charsets.UTF_8),
        textFrame("MVIN", 0, "2", Charsets.UTF_8),
      )
    assertEquals(expected = "Война и мир" to "2", actual = metadata.series to metadata.part)
  }

  @Test
  fun `mp3 title in real latin-1 keeps its accents`() {
    listOf("Müller", "Être à côté", "Ø", "2×3", "Þýðing", "Jäääär", "¿Qué?", "Öö", "Þú ert")
      .forEach { title ->
        assertEquals(
          expected = title,
          actual = id3(textFrame("TIT2", 0, title, Charsets.ISO_8859_1)).title,
        )
      }
  }

  @Test
  fun `mp3 title in ascii stays as it is`() {
    assertEquals(
      expected = "The Way of Kings",
      actual = id3(textFrame("TIT2", 0, "The Way of Kings", Charsets.US_ASCII)).title,
    )
  }

  @Test
  fun `mp3 cyrillic title in utf-8 or utf-16 stays as it is`() {
    assertEquals(
      expected = "Где мои банан? Том 4",
      actual = id3(textFrame("TIT2", 3, "Где мои банан? Том 4", Charsets.UTF_8)).title,
    )
    assertEquals(
      expected = "Где мои банан? Том 4",
      actual = id3(textFrame("TIT2", 1, "Где мои банан? Том 4", Charsets.UTF_16)).title,
    )
  }

  private val windows1251 = Charset.forName("windows-1251")

  private fun id3(vararg frames: ByteArray): Metadata {
    val body = frames.reduce(ByteArray::plus)
    val size = body.size
    val header =
      "ID3".toByteArray() +
        byteArrayOf(
          3,
          0,
          0,
          (size shr 21 and 0x7F).toByte(),
          (size shr 14 and 0x7F).toByte(),
          (size shr 7 and 0x7F).toByte(),
          (size and 0x7F).toByte(),
        )
    val decoded = Id3Decoder().decode(header + body, header.size + body.size)!!
    val builder = Metadata.Builder(fileName = "file")
    repeat(decoded.length()) { builder.read(decoded.get(it)) }
    return builder.build(1.minutes)
  }

  private fun textFrame(
    id: String,
    encoding: Int,
    text: String,
    charset: Charset,
  ) = id3Frame(id, byteArrayOf(encoding.toByte()) + text.toByteArray(charset))

  private fun chapterFrame(subFrame: ByteArray): ByteArray {
    val times = ByteBuffer.allocate(16).putInt(0).putInt(60_000).putInt(-1).putInt(-1).array()
    return id3Frame("CHAP", "ch0\u0000".toByteArray() + times + subFrame)
  }

  private fun id3Frame(
    id: String,
    body: ByteArray,
  ) = id.toByteArray() + ByteBuffer.allocate(4).putInt(body.size).array() + byteArrayOf(0, 0) + body

  private fun text(
    id: String,
    value: String,
  ) = TextInformationFrame(id, null, listOf(value))

  private fun txxx(
    description: String,
    value: String,
  ) = TextInformationFrame("TXXX", description, listOf(value))

  private fun mdta(
    key: String,
    value: String,
  ) = MdtaMetadataEntry(key, value.toByteArray(), MdtaMetadataEntry.TYPE_INDICATOR_STRING)

  private fun seriesAndPart(vararg entries: Entry): Pair<String?, String?> {
    val builder = Metadata.Builder(fileName = "file")
    entries.forEach { builder.read(it) }
    val metadata = builder.build(1.minutes)
    return metadata.series to metadata.part
  }
}
