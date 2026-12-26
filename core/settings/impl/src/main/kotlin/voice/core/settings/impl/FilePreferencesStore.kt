package voice.core.settings.impl

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.plus
import kotlinx.serialization.Serializable
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.download.DownloadStorage
import voice.core.datastore.Store
import voice.core.settings.FileSetting
import voice.core.settings.Setting

@Serializable
internal data class Preferences(
  val downloadOverMobileData: Boolean = false,
  val deviceId: String? = null,
  val askedForNotifications: Boolean = false,
  val downloadStorage: DownloadStorage = DownloadStorage.Phone,
)

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class FilePreferencesStore
internal constructor(private val store: Store<Preferences>, scope: CoroutineScope) :
  PreferencesStore {
  override val downloadOverMobileData: Setting<Boolean> =
    FileSetting(
      scope = scope,
      defaultValue = false,
      read = { store.data.first().downloadOverMobileData },
      write = { enabled ->
        val _ = store.updateData { it.copy(downloadOverMobileData = enabled) }
      },
    )

  // order: The store can emit a folder change before the final file rename fails.
  private val savedStorage = scope.async { Setting(store.data.first().downloadStorage) }
  override val downloadStorage: Flow<DownloadStorage> = flow {
    emitAll(savedStorage.await().flow.filterNotNull())
  }

  override suspend fun setDownloadStorage(storage: DownloadStorage) {
    val setting = savedStorage.await()
    setting.value = store.updateData { it.copy(downloadStorage = storage) }.downloadStorage
  }

  override suspend fun shouldAskForNotifications() = !store.data.first().askedForNotifications

  override suspend fun onAskedForNotifications() {
    val _ = store.updateData { it.copy(askedForNotifications = true) }
  }

  override suspend fun deviceId(): String? = store.data.first().deviceId

  override suspend fun getOrCreateDeviceId(): String {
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
    AudiobookshelfStoresModule.jsonStore(
      context = context,
      fileName = "preferences",
      serializer = Preferences.serializer(),
      defaultValue = Preferences(),
    ),
    scope + Dispatchers.IO,
  )
}
