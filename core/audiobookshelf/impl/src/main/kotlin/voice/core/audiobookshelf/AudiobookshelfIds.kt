package voice.core.audiobookshelf

import voice.core.audiobookshelf.account.Account
import voice.core.data.AUDIOBOOKSHELF_SCHEME
import voice.core.data.BookId
import voice.core.data.ChapterId

// guard: older ids have no owner. No account can claim their unsent changes.
private val Account.itemPrefix: String
  get() = "$AUDIOBOOKSHELF_SCHEME://item/$ownerKey/"

internal fun Account.bookId(itemId: String): BookId = BookId("$itemPrefix$itemId")

internal fun Account.chapterId(
  itemId: String,
  trackIndex: Int,
  ino: String,
): ChapterId = ChapterId("$itemPrefix$itemId/track/$trackIndex/$ino")

internal fun Account.itemId(bookId: BookId): String? =
  bookId.value
    .takeIf { it.startsWith(itemPrefix) }
    ?.removePrefix(itemPrefix)
    ?.takeIf { it.isNotEmpty() && '/' !in it }

internal data class TrackRef(
  val itemId: String,
  val ino: String,
)

internal fun Account.trackRef(uri: String): TrackRef? {
  if (!uri.startsWith(itemPrefix)) return null
  val segments = uri.removePrefix(itemPrefix).split('/')
  if (segments.size != 4 || segments[1] != "track") return null
  val itemId = segments[0].takeIf { it.isNotEmpty() } ?: return null
  val ino = segments[3].takeIf { it.isNotEmpty() } ?: return null
  return TrackRef(itemId = itemId, ino = ino)
}
