package voice.core.audiobookshelf.account

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.security.MessageDigest
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.download.DownloadStorage
import voice.core.data.BookCategory
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@Serializable
internal data class Account(
  val serverUrl: String,
  val userId: String,
  val username: String,
  val accessToken: String,
  val refreshToken: String,
  val libraryIds: List<String>,
  val libraryNames: Map<String, String> = emptyMap(),
  val serverVersion: String,
  val needsLogin: Boolean = false,
  // compat: DataStore reads the file again before each write, including for older accounts
  val loginId: Uuid = Uuid.NIL,
) {
  @Transient
  val ownerKey: String =
    MessageDigest.getInstance("SHA-256")
      .digest("$serverUrl\n$userId".encodeToByteArray())
      .toHexString()

  fun sameOwner(other: Account): Boolean = ownerKey == other.ownerKey

  fun sameLogin(other: Account?): Boolean =
    other != null && loginId == other.loginId && sameOwner(other)
}

@Serializable
internal data class Preferences(
  val downloadOverMobileData: Boolean = false,
  val deviceId: String? = null,
  val askedForNotifications: Boolean = false,
  val downloadStorage: DownloadStorage = DownloadStorage.Phone,
)

/**
 * guard: What Voice last agreed on with the server for a book. A local position that moved away
 * from it was played on this device, a newer [serverLastUpdate] means another device listened.
 */
@Serializable
internal data class SyncedProgress(
  val positionMs: Long,
  val finished: Boolean,
  val serverLastUpdate: Long,
  // format: Audiobookshelf uses zero for both an unopened book and one rewound to the start.
  val currentAtStart: Boolean = false,
) {
  val status: BookCategory
    get() =
      when {
        finished -> BookCategory.FINISHED
        positionMs > 0 || currentAtStart -> BookCategory.CURRENT
        else -> BookCategory.NOT_STARTED
      }
}

@SingleIn(AppScope::class)
internal class AccountStore(store: Setting<Account?>) : Setting<Account?> by store {

  private val loginLock = Mutex()

  val activeLogin: Flow<Account?> =
    store.data
      .map { it?.takeUnless { it.needsLogin } }
      .distinctUntilChanged { old, new -> old?.sameLogin(new) ?: (new == null) }

  suspend fun <T> withLoginLock(block: suspend () -> T): T = loginLock.withLock { block() }

  suspend fun isCurrent(account: Account): Boolean = account.sameLogin(activeLogin.first())

  @Inject
  constructor(
    context: Context,
    factory: SettingFactory,
  ) : this(
    factory.jsonStore(
      context = context,
      fileName = "account",
      serializer = Account.serializer().nullable,
      defaultValue = null,
    ),
  )
}

@SingleIn(AppScope::class)
internal class PreferencesStore(store: Setting<Preferences>) : Setting<Preferences> by store {

  @Inject
  constructor(
    context: Context,
    factory: SettingFactory,
  ) : this(
    factory.jsonStore(
      context = context,
      fileName = "preferences",
      serializer = Preferences.serializer(),
      defaultValue = Preferences(),
    ),
  )
}

@SingleIn(AppScope::class)
internal class SyncedProgressStore(store: Setting<Map<String, SyncedProgress>>) :
  Setting<Map<String, SyncedProgress>> by store {

  @Inject
  constructor(
    context: Context,
    factory: SettingFactory,
  ) : this(
    factory.jsonStore(
      context = context,
      fileName = "syncedProgress",
      serializer = MapSerializer(String.serializer(), SyncedProgress.serializer()),
      defaultValue = emptyMap(),
    ),
  )
}

/**
 * guard: The bookmarks both sides had at the last sync, with their titles. A bookmark that is
 * missing on one side was deleted there when it is in here, and is new on the other side when it
 * isn't.
 */
@SingleIn(AppScope::class)
internal class SyncedBookmarksStore(store: Setting<Map<String, String>>) :
  Setting<Map<String, String>> by store {

  @Inject
  constructor(
    context: Context,
    factory: SettingFactory,
  ) : this(
    factory.jsonStore(
      context = context,
      fileName = "syncedBookmarks",
      serializer = MapSerializer(String.serializer(), String.serializer()),
      defaultValue = emptyMap(),
    ),
  )
}

private fun <T> SettingFactory.jsonStore(
  context: Context,
  fileName: String,
  serializer: KSerializer<T>,
  defaultValue: T,
): Setting<T> {
  return createJson(serializer, defaultValue, audiobookshelfJson) {
    File(context.filesDir, "audiobookshelf/$fileName.json")
  }
}
