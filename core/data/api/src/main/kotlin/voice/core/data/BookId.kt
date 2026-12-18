package voice.core.data

import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = BookIdSerializer::class)
public data class BookId(val value: String) {

  public constructor(uri: Uri) : this(uri.toString())

  public fun toUri(): Uri {
    return value.toUri()
  }
}

public const val AUDIOBOOKSHELF_SCHEME: String = "abs"

public val BookId.isRemote: Boolean
  get() = value.startsWith("$AUDIOBOOKSHELF_SCHEME:")

private const val FREE_BOOK_PREFIX = "librivox://item/"

// product: a free book keeps this id when it leaves the library, so its position stays for the day
// it comes back
public fun freeBookId(archiveIdentifier: String): BookId =
  BookId("$FREE_BOOK_PREFIX$archiveIdentifier")

public val BookId.freeBookIdentifier: String?
  get() =
    value
      .takeIf { it.startsWith(FREE_BOOK_PREFIX) }
      ?.removePrefix(FREE_BOOK_PREFIX)
      ?.takeIf { it.isNotEmpty() }

private const val AUDIO_SERIES_PREFIX = "podcast://series/"

public fun audioSeriesId(seriesIdentifier: String): BookId =
  BookId("$AUDIO_SERIES_PREFIX$seriesIdentifier")

public val BookId.audioSeriesIdentifier: String?
  get() =
    value
      .takeIf { it.startsWith(AUDIO_SERIES_PREFIX) }
      ?.removePrefix(AUDIO_SERIES_PREFIX)
      ?.takeIf { it.isNotEmpty() }

public val BookId.isAudioSeries: Boolean
  get() = audioSeriesIdentifier != null

// product: an audio series is a free book whose chapters are the episodes of a podcast
public val BookId.isFreeBook: Boolean
  get() = freeBookIdentifier != null || isAudioSeries

public val BookId.isStreamed: Boolean
  get() = isRemote || isFreeBook

public fun BookId.isIn(folder: Uri): Boolean {
  val book = toUri()
  // platform: a single file added on its own has a document uri, so nothing is in it
  return DocumentsContract.isTreeUri(folder) &&
    DocumentsContract.isTreeUri(book) &&
    book.authority == folder.authority &&
    DocumentsContract.getTreeDocumentId(book) == DocumentsContract.getTreeDocumentId(folder)
}

public object BookIdSerializer : KSerializer<BookId> {

  override val descriptor: SerialDescriptor
    get() = PrimitiveSerialDescriptor("bookId", PrimitiveKind.STRING)

  override fun deserialize(decoder: Decoder): BookId = BookId(decoder.decodeString())

  override fun serialize(
    encoder: Encoder,
    value: BookId,
  ) {
    encoder.encodeString(value.value)
  }
}
