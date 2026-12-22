package voice.core.foldersync

import kotlin.uuid.Uuid
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.Json
import voice.core.data.BookCategory
import voice.core.data.Bookmark

/**
 * format: What one device knows about its books, in `.voice/sync-<device>.json` inside a library
 * folder. Books are known by their [voice.core.data.syncKey], because their ids differ on every
 * device.
 */
@Serializable internal data class SyncFile(val books: Map<String, SyncedBook>)

/**
 * compat: Every field has its own time, so an app that doesn't know a field yet never overwrites
 * it.
 *
 * @param deletedBookmarks when each bookmark was deleted, by its id, so another device doesn't
 *   bring it back
 */
@Serializable
internal data class SyncedBook(
  val place: SyncedPlace? = null,
  val name: SyncedText? = null,
  val author: SyncedText? = null,
  val series: SyncedText? = null,
  val part: SyncedText? = null,
  val hidden: SyncedFlag? = null,
  val bookmarks: Map<Uuid, SyncedBookmark> = emptyMap(),
  val deletedBookmarks: Map<Uuid, Long> = emptyMap(),
)

@Serializable
internal data class SyncedPlace(
  val file: Int,
  val position: Long,
  val playedAt: Long,
  val status: BookCategory? = null,
) {
  // compat: Older versions require speed and ignore zero.
  @OptIn(ExperimentalSerializationApi::class)
  @EncodeDefault
  @Serializable(with = IgnoredSpeed::class)
  private val speed = 0F
}

private object IgnoredSpeed : KSerializer<Float> by Float.serializer() {
  override fun deserialize(decoder: Decoder): Float {
    val _ = decoder.decodeFloat()
    return 0F
  }
}

@Serializable
internal data class SyncedText(
  val value: String?,
  val changedAt: Long,
)

@Serializable
internal data class SyncedFlag(
  val value: Boolean,
  val changedAt: Long,
)

@Serializable
internal data class SyncedBookmark(
  val file: Int,
  val time: Long,
  val title: String? = null,
  val kind: Bookmark.Kind = Bookmark.Kind.Note,
  val addedAt: Long,
  val changedAt: Long,
)

private val json = Json {
  ignoreUnknownKeys = true
  // compat: a bookmark kind this version doesn't know yet reads as a note
  coerceInputValues = true
}

internal fun SyncFile.encode(): String = json.encodeToString(this)

// guard: a sync tool can leave a file half-written
internal fun parseSyncFile(text: String): SyncFile? =
  try {
    json.decodeFromString<SyncFile>(text)
  } catch (_: IllegalArgumentException) {
    null
  }
