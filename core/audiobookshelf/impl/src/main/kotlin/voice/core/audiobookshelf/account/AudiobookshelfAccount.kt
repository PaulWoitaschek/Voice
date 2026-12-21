package voice.core.audiobookshelf.account

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.AudiobookshelfConnection
import voice.core.audiobookshelf.LibrariesPreview
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.login.LibrariesPreviews
import voice.core.audiobookshelf.login.serverName
import voice.core.audiobookshelf.sync.AudiobookshelfSync
import voice.core.data.isRemote
import voice.core.data.store.CurrentBookStore
import voice.core.playback.PlayerController

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class AudiobookshelfAccount
internal constructor(
  private val accountStore: AccountStore,
  private val http: AudiobookshelfHttp,
  private val previews: LibrariesPreviews,
  private val sync: AudiobookshelfSync,
  private val downloads: AudiobookshelfDownloads,
  private val currentBookStore: CurrentBookStore,
  private val playerController: PlayerController,
  private val analytics: Analytics,
) : ServerAccount {

  override val connection: Flow<AudiobookshelfConnection?> =
    accountStore.data.map { it?.toConnection() }.distinctUntilChanged()

  override val serverName: Flow<String?> = connection.map { it?.serverName }.distinctUntilChanged()

  override suspend fun isConnected(): Boolean = accountStore.data.first() != null

  override suspend fun libraries(): LibrariesPreview? {
    val account = accountStore.data.first() ?: return null
    return previews.load(account, stored = true)?.takeIf { accountStore.isCurrent(account) }
  }

  override suspend fun setLibraries(libraryIds: List<String>) {
    val account = accountStore.data.first() ?: return
    accountStore.updateData { if (account.sameLogin(it)) it?.copy(libraryIds = libraryIds) else it }
    sync.sync(force = true)
  }

  internal suspend fun stopPlaybackAndSync() {
    sync.cancel()
    val loaded = playerController.livePlaybackState()?.bookId ?: currentBookStore.data.first()
    if (loaded?.isRemote == true) playerController.unload(loaded)
  }

  override suspend fun signOut() {
    signOut(accountStore.data.first() ?: return)
  }

  internal suspend fun signOut(previous: Account) {
    val account =
      accountStore.withLoginLock {
        val current = accountStore.data.first() ?: return@withLoginLock null
        if (!previous.sameLogin(current)) return@withLoginLock null
        analytics.event("audiobookshelf_signed_out")
        withContext(NonCancellable) {
          accountStore.updateData { null }
          stopPlaybackAndSync()
          sync.hideOtherAccounts(null)
          downloads.removeServerDownloads()
          sync.onSignedOut()
        }
        current
      } ?: return
    // order: last, as a server that can't be reached takes a while to answer
    try {
      @Suppress("RETURN_VALUE_NOT_USED") http.api(account.serverUrl).logout(account.refreshToken)
    } catch (_: IOException) {}
  }
}

private fun Account.toConnection() =
  AudiobookshelfConnection(
    serverName = serverName(serverUrl),
    username = username,
    libraryIds = libraryIds,
    needsLogin = needsLogin,
  )
