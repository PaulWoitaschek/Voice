package voice.core.audiobookshelf.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.core.content.getSystemService
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.isRemote
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.FileChangeResult
import voice.core.playback.PlayerController
import voice.core.playback.awaitPause
import voice.core.playback.playstate.PlayStateManager

private val MIN_SYNC_INTERVAL = 1.minutes

@SingleIn(AppScope::class)
@Inject
public class AudiobookshelfSync
internal constructor(
  private val accountStore: AccountStore,
  private val http: AudiobookshelfHttp,
  private val librarySync: LibrarySync,
  private val progressSync: ProgressSync,
  private val bookmarkSync: BookmarkSync,
  private val downloads: AudiobookshelfDownloads,
  private val playerController: PlayerController,
  private val listeningSessionReporter: ListeningSessionReporter,
  private val listeningSessionSync: ListeningSessionSync,
  private val bookRepository: BookRepository,
  private val contentRepo: BookContentRepo,
  private val playStateManager: PlayStateManager,
  private val context: Context,
  private val currentBookStore: CurrentBookStore,
) {

  // guard: a sync must never take the app down, whatever the server answers
  private val scope =
    CoroutineScope(
      SupervisorJob() +
        Dispatchers.IO +
        CoroutineExceptionHandler { _, throwable ->
          Logger.w(throwable, "Syncing with the server failed")
        },
    )
  private val mutex = Mutex()
  private val bookRefreshes = scope + SupervisorJob(scope.coroutineContext.job)
  private var syncJob: Job? = null
  private var retryOnPause: Job? = null
  @Volatile private var pendingFiles: Set<BookId> = emptySet()
  private var started = false
  private var lastSyncAt: Long? = null

  @Volatile private var resyncRequested = false
  private var validatedNetwork: Network? = null

  public val syncing: StateFlow<Boolean>
    field = MutableStateFlow(false)

  public val reachability: StateFlow<ServerReachability>
    field = MutableStateFlow(ServerReachability.Unknown)

  internal fun start() {
    if (started) return
    started = true
    scope.launch {
      accountStore.withLoginLock { hideOtherAccounts(accountStore.data.first()) }
    }
    listeningSessionReporter.start(scope)
    scope.launch { pushLocalChanges() }
    syncWhenOnline()
    sync(force = true)
  }

  // guard: the network callback calls this from another thread
  @Synchronized
  public fun sync(force: Boolean = false) {
    if (syncJob?.isActive == true) {
      // guard: the running sync may have read the account before it changed
      if (force) resyncRequested = true
      return
    }
    val last = lastSyncAt
    if (
      !force &&
        last != null &&
        SystemClock.elapsedRealtime() - last < MIN_SYNC_INTERVAL.inWholeMilliseconds
    )
      return
    syncJob = scope.launch {
      mutex.withLock {
        syncing.value = true
        try {
          do {
            resyncRequested = false
            val account = accountStore.activeLogin.first() ?: break
            syncNow(account)
          } while (resyncRequested)
        } finally {
          syncing.value = false
        }
      }
    }
  }

  internal fun refreshBook(bookId: BookId): Job = bookRefreshes.launch {
    mutex.withLock {
      val account = accountStore.activeLogin.first() ?: return@withLock
      if (bookId in pendingFiles) return@withLock sync(force = true)
      val pending = mutableMapOf<BookId, FileChangeResult>()
      val change = librarySync.refreshBook(account, bookId, pending)
      if (!accountStore.isCurrent(account)) return@withLock
      if (pending.isNotEmpty()) rememberPendingFiles(account, pending, complete = false)
      when (change) {
        BookChange.Marks -> playerController.refreshSeries(bookId)
        BookChange.Files -> downloads.reconcile(bookId)
        null -> Unit
      }
    }
  }

  internal suspend fun refreshProgress(bookId: BookId) {
    val account = accountStore.activeLogin.first() ?: return
    if (bookId in pendingFiles) return
    progressSync.pull(account, bookId)
  }

  internal suspend fun cancel() {
    resyncRequested = false
    syncJob?.cancelAndJoin()
    bookRefreshes.coroutineContext.job.children.forEach { it.cancelAndJoin() }
    retryOnPause?.cancelAndJoin()
  }

  internal suspend fun hideOtherAccounts(account: Account?) {
    fun BookId.hidden() = isRemote && account?.itemId(this) == null
    val hidden = contentRepo.all().filter { it.isActive && it.id.hidden() }.map { it.id }.toSet()
    if (hidden.isNotEmpty()) bookRepository.updateBooks(hidden) { it.copy(isActive = false) }
    currentBookStore.clearIf { it.hidden() }
  }

  internal suspend fun syncNow(account: Account) {
    try {
      val api = http.authenticatedApi(account)
      val beforeFirstRead = progressSync.beginRead()
      val userBeforeLibrary = api.me()
      if (userBeforeLibrary.id != account.userId || !accountStore.isCurrent(account)) return
      reachability.value = ServerReachability.Reachable
      // order: the library sync can take a while, and a book that starts to play before its place
      // arrived overwrites the place of the other device
      progressSync.syncAll(
        account,
        userBeforeLibrary.mediaProgress,
        beforeFirstRead,
        beforeLibrary = true,
        pendingFiles = pendingFiles,
      )
      val libraryReady = syncLibrary(account)
      // order: this covers the books the library sync just fetched and what moved during it
      val beforeSecondRead = progressSync.beginRead()
      val user = api.me()
      if (user.id != account.userId || !accountStore.isCurrent(account)) return
      // guard: A bookmark in a longer replacement would move to the end of the old files.
      val books = bookRepository.all().filterNot { it.id in pendingFiles }
      progressSync.syncAll(
        account,
        user.mediaProgress,
        beforeSecondRead,
        beforeLibrary = !libraryReady,
        pendingFiles = pendingFiles,
      )
      user.bookmarks?.let { bookmarkSync.sync(account, it, books) }
      lastSyncAt = SystemClock.elapsedRealtime()
      try {
        listeningSessionSync.sync(account, api, user.mediaProgress)
      } catch (_: IOException) {
        Logger.d("Could not load listening history")
      }
    } catch (e: IOException) {
      Logger.d("Could not reach the server: ${e::class.simpleName}")
      reachability.value = ServerReachability.Unreachable
    } catch (e: HttpException) {
      Logger.w(e, "Could not sync with the server: HTTP ${e.code()}")
    } catch (e: SerializationException) {
      Logger.w(e, "The server answered in an unexpected way")
    }
  }

  internal suspend fun pushLocalChanges() {
    accountStore.activeLogin.collectLatest { account ->
      if (account != null) pushLocalChanges(account)
    }
  }

  private suspend fun pushLocalChanges(account: Account) = coroutineScope {
    class Watcher(bookId: BookId) {
      val signals = Channel<Unit>(Channel.CONFLATED)
      val retry = AtomicBoolean()
      val job = launch {
        signals.receiveAsFlow().debounce(3.seconds).collect {
          // mirror: [ListeningSessionReporter] sends the position of the book that plays
          val playing = playStateManager.playState == PlayStateManager.PlayState.Playing(bookId)
          if (playing || bookId in pendingFiles) return@collect
          val pushed =
            try {
              progressSync.push(account, bookId)
            } catch (_: IOException) {
              false
            }
          retry.set(!pushed)
        }
      }
    }

    var previous = emptyMap<BookId, Pair<Long, BookCategory>>()
    val watchers = mutableMapOf<BookId, Watcher>()
    bookRepository
      .flow()
      .map { books ->
        books
          .filter { account.itemId(it.id) != null && it.id !in pendingFiles }
          .associate { it.id to (it.position to it.content.status) }
      }
      .distinctUntilChanged()
      .collect { positions ->
        for (removed in watchers.keys - positions.keys) {
          watchers.remove(removed)?.job?.cancel()
        }
        for ((bookId, position) in positions) {
          // order: only the full sync can compare a stored position with the server on first read.
          val before = previous[bookId] ?: continue
          val retry = watchers[bookId]?.retry?.getAndSet(false) == true
          if (!retry && before == position) continue
          val _ = watchers.getOrPut(bookId) { Watcher(bookId) }.signals.trySend(Unit)
        }
        previous = positions
      }
  }

  private suspend fun syncLibrary(account: Account): Boolean {
    val pending = mutableMapOf<BookId, FileChangeResult>()
    var complete = false
    try {
      librarySync.sync(account, pending, pendingFiles)
      complete = true
    } catch (e: HttpException) {
      Logger.w(e, "Could not sync the library: HTTP ${e.code()}")
    } catch (e: SerializationException) {
      Logger.w(e, "The server answered the library sync in an unexpected way")
    } finally {
      if (accountStore.isCurrent(account)) {
        rememberPendingFiles(account, pending, complete)
        if (complete) downloads.reconcile()
      }
    }
    return complete
  }

  private fun rememberPendingFiles(
    account: Account,
    pending: Map<BookId, FileChangeResult>,
    complete: Boolean,
  ) {
    val previous = pendingFiles
    // guard: a later batch can fail after playback deferred a replacement.
    pendingFiles = if (complete) pending.keys else previous + pending.keys
    val deferred = pending.filterValues { it == FileChangeResult.Deferred }.keys
    val playing = (playStateManager.playState as? PlayStateManager.PlayState.Playing)?.bookId
    val retry = playing in deferred || deferred.any { it !in previous }
    if (complete || retry) retryOnPause?.cancel()
    if (retry) {
      retryOnPause = scope.launch {
        playStateManager.awaitPause(deferred)
        if (accountStore.isCurrent(account)) sync(force = true)
      }
    }
  }

  private fun syncWhenOnline() {
    val connectivityManager = context.getSystemService<ConnectivityManager>() ?: return
    val callback =
      object : ConnectivityManager.NetworkCallback() {
        // perf: capabilities change all the time, only a network that just got online is worth a
        // sync
        override fun onCapabilitiesChanged(
          network: Network,
          networkCapabilities: NetworkCapabilities,
        ) {
          val validated =
            networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
          if (validated && network != validatedNetwork) {
            validatedNetwork = network
            sync(force = true)
          } else if (!validated && network == validatedNetwork) {
            validatedNetwork = null
          }
        }

        override fun onLost(network: Network) {
          if (network == validatedNetwork) validatedNetwork = null
          reachability.value = ServerReachability.Unreachable
        }
      }
    try {
      connectivityManager.registerDefaultNetworkCallback(callback)
    } catch (e: SecurityException) {
      // platform: Android 11 can reject the callback during app startup.
      Logger.w(e, "Could not watch the network")
    }
  }

  internal fun onSignedOut() {
    pendingFiles = emptySet()
    lastSyncAt = null
    reachability.value = ServerReachability.Unknown
  }
}
