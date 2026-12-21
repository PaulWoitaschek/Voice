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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
import voice.core.data.BookId
import voice.core.data.isRemote
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.playback.PlayerController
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
    scope.launch { hideBooksWithoutAccount() }
    listeningSessionReporter.start(scope)
    pushLocalChanges()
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
            val account = accountStore.data.first()?.takeUnless { it.needsLogin } ?: break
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
      val change = librarySync.refreshBook(bookId)
      // order: a library sync can update the stored chapters before the player opens offline
      playerController.refreshSeries(bookId)
      if (change == BookChange.Files) downloads.reconcile(bookId)
    }
  }

  internal suspend fun refreshProgress(bookId: BookId) {
    val account = accountStore.data.first()?.takeUnless { it.needsLogin } ?: return
    progressSync.pull(account, bookId)
  }

  internal suspend fun cancel() {
    resyncRequested = false
    syncJob?.cancelAndJoin()
    bookRefreshes.coroutineContext.job.children.forEach { it.cancelAndJoin() }
  }

  // guard: the books of a server stay hidden while signed out, for example after a restore from a
  // backup without the login
  private suspend fun hideBooksWithoutAccount() {
    if (accountStore.data.first() != null) return
    contentRepo
      .all()
      .filter { it.isActive && it.id.isRemote }
      .forEach { contentRepo.put(it.copy(isActive = false)) }
  }

  internal suspend fun syncNow(account: Account) {
    try {
      val api = http.authenticatedApi(account.serverUrl)
      val userBeforeLibrary = api.me()
      reachability.value = ServerReachability.Reachable
      // order: the library sync can take a while, and a book that starts to play before its place
      // arrived overwrites the place of the other device
      progressSync.syncAll(account, userBeforeLibrary.mediaProgress, beforeLibrary = true)
      syncLibrary(account)
      // order: this covers the books the library sync just fetched and what moved during it
      val user = api.me()
      val books = bookRepository.all()
      progressSync.syncAll(account, user.mediaProgress)
      bookmarkSync.sync(account, user.bookmarks, books)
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

  // guard: a book that moved since Voice started, like after a seek. What moved before goes through
  // the sync, which first
  // checks whether another device listened since.
  private fun pushLocalChanges() {
    scope.launch {
      var previous: Map<BookId, Long>? = null
      bookRepository
        .flow()
        .map { books ->
          books.filter { it.id.isRemote }.associate { it.id to it.position }
        }
        .distinctUntilChanged()
        // perf: while playing the position changes all the time and the listening session sends it
        .debounce(3.seconds)
        .collect { positions ->
          val before = previous
          if (before == null) {
            previous = positions
            return@collect
          }
          // mirror: [ListeningSessionReporter] sends the position of the book that plays
          val playing = (playStateManager.playState as? PlayStateManager.PlayState.Playing)?.bookId
          val moved =
            positions.keys.filter { it in before && before[it] != positions[it] && it != playing }
          val pushed = mutableSetOf<BookId>()
          val account = accountStore.data.first()?.takeUnless { it.needsLogin }
          if (account != null) {
            for (bookId in moved) {
              if (!progressSync.push(account, bookId)) break
              pushed += bookId
            }
          }
          // guard: what couldn't go up stays moved, so it goes up with the next change
          previous = positions.mapValues { (bookId, position) ->
            if (bookId in moved && bookId !in pushed) before.getValue(bookId) else position
          }
        }
    }
  }

  private suspend fun syncLibrary(account: Account) {
    try {
      librarySync.sync(account)
      downloads.reconcile()
    } catch (e: HttpException) {
      // guard: the progress and the bookmarks still go both ways
      Logger.w(e, "Could not sync the library: HTTP ${e.code()}")
    } catch (e: SerializationException) {
      Logger.w(e, "The server answered the library sync in an unexpected way")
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
    reachability.value = ServerReachability.Unknown
  }
}
