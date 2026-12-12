package voice.features.audiobookshelf.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.AudiobookshelfConnection
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.ServerLibrary
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.audiobookshelf.download.DownloadStorage
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.BookId
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@Inject
class AudiobookshelfSettingsViewModel(
  private val serverAccount: ServerAccount,
  private val serverLibrary: ServerLibrary,
  private val downloads: ServerDownloads,
  private val navigator: Navigator,
  dispatcherProvider: DispatcherProvider,
) {

  private val scope = MainScope(dispatcherProvider)
  private var libraries by mutableStateOf<List<LibraryViewState>?>(null)
  private var librariesUnavailable by mutableStateOf(false)
  private var confirmSignOut by mutableStateOf(false)
  private var confirmStorage by mutableStateOf<DownloadStorage?>(null)
  private var signedOut = false

  @Composable
  internal fun viewState(): AudiobookshelfSettingsViewState? {
    val connection: AudiobookshelfConnection? by remember {
      serverAccount.connection
    }
      .collectAsState(initial = null)
    val reachability by serverLibrary.reachability.collectAsState()
    val syncing by serverLibrary.syncing.collectAsState()
    val usedBytes by remember { downloads.usedBytes }.collectAsState(initial = 0L)
    val books by remember { downloads.books }.collectAsState(initial = emptyList())
    val downloadOverMobileData by remember {
      downloads.downloadOverMobileData
    }
      .collectAsState(initial = false)
    val storage by remember { downloads.storage }.collectAsState(initial = null)
    LaunchedEffect(reachability) {
      if (libraries == null) loadLibraries()
    }
    val current = connection ?: return null
    return AudiobookshelfSettingsViewState(
      serverName = current.serverName,
      username = current.username,
      status =
        when {
          current.needsLogin -> ServerStatus.NeedsLogin
          syncing -> ServerStatus.Syncing
          reachability == ServerReachability.Unreachable -> ServerStatus.Offline
          else -> ServerStatus.Connected
        },
      libraries = libraries?.map { it.copy(selected = it.id in current.libraryIds) },
      librariesUnavailable = librariesUnavailable,
      usedBytes = usedBytes,
      downloads =
        books.map { download ->
          DownloadViewState(
            bookId = download.book.id,
            name = download.book.name,
            cover = download.book.coverUrl,
            state = download.state,
          )
        },
      downloadOverMobileData = downloadOverMobileData,
      storage =
        storage
          ?.takeIf { it.sdCardPresent || it.chosen == DownloadStorage.SdCard }
          ?.let { StorageViewState(chosen = it.chosen, sdCardMissing = it.sdCardMissing) },
      confirmStorage = confirmStorage,
      confirmSignOut = confirmSignOut,
    )
  }

  private suspend fun loadLibraries() {
    val preview = serverAccount.libraries()
    librariesUnavailable = preview == null
    if (preview == null) return
    libraries =
      preview.libraries.map { library ->
        LibraryViewState(
          id = library.id,
          name = library.name,
          bookCount = library.bookCount,
          selected = false,
        )
      }
  }

  internal fun onLibraryToggle(
    id: String,
    selectedIds: List<String>,
  ) {
    val updated = if (id in selectedIds) selectedIds - id else selectedIds + id
    // product: without a library there would be nothing left to sync
    if (updated.isEmpty()) return
    scope.launch {
      serverAccount.setLibraries(updated)
    }
  }

  internal fun onDownloadOverMobileDataChange(enabled: Boolean) {
    scope.launch {
      downloads.setDownloadOverMobileData(enabled)
    }
  }

  internal fun onStorageSelect(storage: DownloadStorage) {
    scope.launch {
      val current = downloads.storage.first()
      if (current.chosen == storage) return@launch
      // guard: while the SD card is missing its downloads don't show, but a switch removes them
      if (!current.sdCardMissing && downloads.books.first().isEmpty()) {
        downloads.setStorage(storage)
      } else {
        confirmStorage = storage
      }
    }
  }

  internal fun onConfirmStorage() {
    val storage = confirmStorage ?: return
    confirmStorage = null
    scope.launch {
      downloads.setStorage(storage)
    }
  }

  internal fun onDismissStorage() {
    confirmStorage = null
  }

  internal fun onRemoveDownload(bookId: BookId) {
    scope.launch {
      downloads.remove(bookId)
    }
  }

  internal fun onRetryDownload(bookId: BookId) {
    scope.launch {
      downloads.download(bookId)
    }
  }

  internal fun onRemoveDownloads() {
    scope.launch {
      downloads.removeAll()
    }
  }

  internal fun onSignInAgain() {
    navigator.goTo(Destination.AudiobookshelfLogin(Origin.Default, renew = true))
  }

  internal fun onSyncNow() {
    serverLibrary.sync(force = true)
  }

  internal fun onSignOut() {
    confirmSignOut = true
  }

  internal fun onDismissSignOut() {
    confirmSignOut = false
  }

  internal fun onConfirmSignOut() {
    if (signedOut) return
    signedOut = true
    confirmSignOut = false
    navigator.goBack()
    // platform: the screen is gone by then, the sign out finishes anyway
    scope.launch {
      serverAccount.signOut()
    }
  }

  internal fun onBack() {
    navigator.goBack()
  }
}

internal data class AudiobookshelfSettingsViewState(
  val serverName: String,
  val username: String,
  val status: ServerStatus,
  val libraries: List<LibraryViewState>?,
  val librariesUnavailable: Boolean = false,
  val usedBytes: Long,
  val downloads: List<DownloadViewState> = emptyList(),
  val downloadOverMobileData: Boolean,
  val storage: StorageViewState? = null,
  val confirmStorage: DownloadStorage? = null,
  val confirmSignOut: Boolean,
) {
  val selectedLibraryIds: List<String>
    get() = libraries.orEmpty().filter { it.selected }.map { it.id }
}

internal data class DownloadViewState(
  val bookId: BookId,
  val name: String,
  val cover: String?,
  val state: BookDownloadState,
)

internal data class StorageViewState(
  val chosen: DownloadStorage,
  val sdCardMissing: Boolean,
)

internal data class LibraryViewState(
  val id: String,
  val name: String,
  val bookCount: Int,
  val selected: Boolean,
)

internal enum class ServerStatus {
  Connected,
  Syncing,
  Offline,
  NeedsLogin,
}
