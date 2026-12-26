package voice.core.audiobookshelf.account

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.download.DownloadStorage
import voice.core.data.BookCategory
import voice.core.settings.Setting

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
internal class AccountStore(store: DataStore<Account?>) : DataStore<Account?> by store {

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
  ) : this(
    jsonStore(
      context = context,
      fileName = "account",
      serializer = Account.serializer().nullable,
      defaultValue = null,
    ),
  )
}

@SingleIn(AppScope::class)
internal class PreferencesStore(private val store: DataStore<Preferences>, scope: CoroutineScope) {
  val downloadOverMobileData =
    Setting(
      scope = scope,
      defaultValue = false,
      read = { store.data.first().downloadOverMobileData },
      write = { enabled ->
        val _ = store.updateData { it.copy(downloadOverMobileData = enabled) }
      },
    )

  // order: DataStore can emit a folder change before the final file rename fails.
  private val savedStorage = scope.async { Setting(store.data.first().downloadStorage) }
  val downloadStorage: Flow<DownloadStorage> = flow {
    emitAll(savedStorage.await().flow.filterNotNull())
  }

  suspend fun setDownloadStorage(storage: DownloadStorage) {
    val setting = savedStorage.await()
    setting.value = store.updateData { it.copy(downloadStorage = storage) }.downloadStorage
  }

  suspend fun shouldAskForNotifications() = !store.data.first().askedForNotifications

  suspend fun onAskedForNotifications() {
    val _ = store.updateData { it.copy(askedForNotifications = true) }
  }

  suspend fun deviceId(): String? = store.data.first().deviceId

  suspend fun getOrCreateDeviceId(): String {
    deviceId()?.let {
      return it
    }
    return store
      .updateData { preferences ->
        if (preferences.deviceId != null) preferences
        else preferences.copy(deviceId = Uuid.random().toString())
      }
      .deviceId!!
  }

  @Inject
  constructor(
    context: Context,
    scope: CoroutineScope,
  ) : this(
    jsonStore(
      context = context,
      fileName = "preferences",
      serializer = Preferences.serializer(),
      defaultValue = Preferences(),
    ),
    scope + Dispatchers.IO,
  )
}

@SingleIn(AppScope::class)
internal class SyncedProgressStore(store: DataStore<Map<String, SyncedProgress>>) :
  DataStore<Map<String, SyncedProgress>> by store {

  @Inject
  constructor(
    context: Context,
  ) : this(
    jsonStore(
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
internal class SyncedBookmarksStore(store: DataStore<Map<String, String>>) :
  DataStore<Map<String, String>> by store {

  @Inject
  constructor(
    context: Context,
  ) : this(
    jsonStore(
      context = context,
      fileName = "syncedBookmarks",
      serializer = MapSerializer(String.serializer(), String.serializer()),
      defaultValue = emptyMap(),
    ),
  )
}

private fun <T> jsonStore(
  context: Context,
  fileName: String,
  serializer: KSerializer<T>,
  defaultValue: T,
): DataStore<T> {
  return DataStoreFactory.create(
    serializer =
      object : Serializer<T> {
        override val defaultValue: T = defaultValue

        override suspend fun readFrom(input: InputStream): T {
          return try {
            audiobookshelfJson.decodeFromString(serializer, input.readBytes().decodeToString())
          } catch (e: SerializationException) {
            throw CorruptionException("Could not read $fileName", e)
          }
        }

        override suspend fun writeTo(
          t: T,
          output: OutputStream,
        ) {
          output.write(audiobookshelfJson.encodeToString(serializer, t).encodeToByteArray())
        }
      },
  ) {
    File(context.filesDir, "audiobookshelf/$fileName.json")
  }
}
