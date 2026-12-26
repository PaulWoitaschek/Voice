package voice.core.audiobookshelf.account

import java.security.MessageDigest
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import voice.core.audiobookshelf.download.DownloadStorage
import voice.core.data.BookCategory
import voice.core.settings.Setting

@Serializable
data class Account(
  val serverUrl: String,
  val userId: String,
  val username: String,
  val accessToken: String,
  val refreshToken: String,
  val libraryIds: List<String>,
  val libraryNames: Map<String, String> = emptyMap(),
  val serverVersion: String,
  val needsLogin: Boolean = false,
  // compat: Older accounts need the same login ID each time Voice reads the file.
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

/**
 * guard: What Voice last agreed on with the server for a book. A local position that moved away
 * from it was played on this device, a newer [serverLastUpdate] means another device listened.
 */
@Serializable
data class SyncedProgress(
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

private typealias Update<T> = suspend (suspend (T) -> T) -> T

class AccountStore(val data: Flow<Account?>, private val update: Update<Account?>) {
  private val loginLock = Mutex()

  val activeLogin: Flow<Account?> =
    data
      .map { it?.takeUnless { it.needsLogin } }
      .distinctUntilChanged { old, new -> old?.sameLogin(new) ?: (new == null) }

  suspend fun <T> withLoginLock(block: suspend () -> T): T = loginLock.withLock { block() }

  suspend fun isCurrent(account: Account): Boolean = account.sameLogin(activeLogin.first())

  @IgnorableReturnValue
  suspend fun updateData(change: (Account?) -> Account?): Account? = update { change(it) }
}

interface PreferencesStore {
  val downloadOverMobileData: Setting<Boolean>
  val downloadStorage: Flow<DownloadStorage>

  suspend fun setDownloadStorage(storage: DownloadStorage)

  suspend fun shouldAskForNotifications(): Boolean

  suspend fun onAskedForNotifications()

  suspend fun deviceId(): String?

  suspend fun getOrCreateDeviceId(): String
}

class SyncedProgressStore(
  val data: Flow<Map<String, SyncedProgress>>,
  private val update: Update<Map<String, SyncedProgress>>,
) {
  suspend fun save(changes: Map<String, SyncedProgress>) {
    val _ = update { it + changes }
  }
}

/**
 * guard: The bookmarks both sides had at the last sync, with their titles. A bookmark that is
 * missing on one side was deleted there when it is in here, and is new on the other side when it
 * isn't.
 */
class SyncedBookmarksStore(
  val data: Flow<Map<String, String>>,
  private val update: Update<Map<String, String>>,
) {
  suspend fun replace(titles: Map<String, String>) {
    val _ = update { titles }
  }
}
