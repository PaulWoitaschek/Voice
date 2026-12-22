package voice.core.audiobookshelf.sync

import android.os.Build
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.api.DeviceInfo
import voice.core.audiobookshelf.api.SessionSyncRequest
import voice.core.audiobookshelf.api.StartSessionRequest
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.common.AppInfoProvider
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.ListeningTime
import voice.core.playback.playstate.PlayStateManager

private val REPORT_INTERVAL = 30.seconds
private val CLOSE_AFTER_PAUSE = 10.minutes

/**
 * format: Tells the server what is played, the way its own apps do: a listening session per stretch
 * of listening, synced while playing. That keeps the progress current on the other devices and
 * fills the listening stats of the server. Without a connection the progress is sent later by the
 * [ProgressSync].
 */
@SingleIn(AppScope::class)
@Inject
internal class ListeningSessionReporter(
  private val http: AudiobookshelfHttp,
  private val accountStore: AccountStore,
  private val preferencesStore: PreferencesStore,
  private val currentBookStore: CurrentBookStore,
  private val playStateManager: PlayStateManager,
  private val listeningTime: ListeningTime,
  private val progressSync: ProgressSync,
  private val appInfoProvider: AppInfoProvider,
) {

  fun start(scope: CoroutineScope) {
    scope.launch {
      accountStore.activeLogin.collectLatest { account ->
        if (account != null) listen(account)
      }
    }
  }

  private suspend fun listen(account: Account) = coroutineScope {
    currentBookStore.data.distinctUntilChanged().collectLatest { bookId ->
      if (bookId == null || account.itemId(bookId) == null) return@collectLatest
      val reports = Reports(account, bookId)
      try {
        playStateManager.playStateFlow.collectLatest { playState ->
          if (playState == PlayStateManager.PlayState.Playing(bookId)) {
            reports.reportWhilePlaying(this)
          } else {
            delay(CLOSE_AFTER_PAUSE)
            reports.close()
          }
        }
      } finally {
        launch { reports.close() }
      }
    }
  }

  private inner class Reports(private val account: Account, private val bookId: BookId) {
    private var session: String? = null
    private var pendingPause: Job? = null

    suspend fun reportWhilePlaying(scope: CoroutineScope) {
      var completed = Duration.ZERO
      var reported = Duration.ZERO
      var next = REPORT_INTERVAL

      suspend fun report(elapsed: Duration) {
        try {
          progressSync.report(account, bookId) { book ->
            send(book) {
              // order: a pause can cancel a request that the server already received.
              (elapsed - reported).also { reported = elapsed }
            }
          }
        } catch (_: IOException) {}
      }

      try {
        listeningTime.playing.collectLatest { interval ->
          if (interval?.bookId != bookId) return@collectLatest
          try {
            while (true) {
              delay(next - completed - interval.elapsed)
              val elapsed = completed + interval.elapsed
              next = elapsed + REPORT_INTERVAL
              report(elapsed)
            }
          } finally {
            completed += interval.elapsed
          }
        }
      } finally {
        // order: queue this pause before the next play, without holding up its clock.
        pendingPause = scope.launch(start = CoroutineStart.UNDISPATCHED) { report(completed) }
      }
    }

    private suspend fun send(book: Book, takeListeningTime: () -> Duration): Boolean {
      val itemId = account.itemId(book.id) ?: return false
      val api = http.authenticatedApi(account)
      suspend fun startSession(): String? {
        val id = api.startSession(itemId, startSessionRequest()).id
        if (!accountStore.isCurrent(account)) return null
        session = id
        return id
      }

      try {
        val previous = session
        val sessionId = previous ?: startSession() ?: return false
        val request =
          SessionSyncRequest(
            currentTime = book.position / 1000.0,
            timeListened = takeListeningTime() / 1.seconds,
            duration = book.duration / 1000.0,
          )
        var response = api.syncSession(sessionId, request)
        // guard: only a missing session confirms that the server did not count the interval.
        if (previous != null && response.code() == 404) {
          session = null
          if (!accountStore.isCurrent(account)) return false
          response = api.syncSession(startSession() ?: return false, request)
        }
        if (response.isSuccessful) return true
        if (response.code() == 404) session = null
        Logger.w("Could not sync the listening session: ${response.code()}")
      } catch (_: IOException) {} catch (e: HttpException) {
        Logger.w(e, "Could not start a listening session: HTTP ${e.code()}")
      } catch (e: SerializationException) {
        Logger.w(e, "Could not start a listening session")
      }
      return false
    }

    // guard: the last report already sent the position, and by now another device may have moved on
    suspend fun close() {
      pendingPause?.join()
      val closing = session ?: return
      session = null
      try {
        @Suppress("RETURN_VALUE_NOT_USED") http.authenticatedApi(account).closeSession(closing)
      } catch (_: IOException) {}
    }
  }

  private suspend fun startSessionRequest(): StartSessionRequest {
    return StartSessionRequest(
      deviceInfo =
        DeviceInfo(
          clientName = "Voice",
          clientVersion = appInfoProvider.versionName,
          manufacturer = Build.MANUFACTURER,
          model = Build.MODEL,
          sdkVersion = Build.VERSION.SDK_INT,
          deviceId = deviceId(),
        ),
      mediaPlayer = "Voice",
      forceDirectPlay = true,
      forceTranscode = false,
      supportedMimeTypes = SUPPORTED_MIME_TYPES,
    )
  }

  private suspend fun deviceId(): String {
    val stored = preferencesStore.data.first().deviceId
    if (stored != null) return stored
    return preferencesStore
      .updateData { preferences ->
        if (preferences.deviceId != null) preferences
        else preferences.copy(deviceId = Uuid.random().toString())
      }
      .deviceId!!
  }
}

private val SUPPORTED_MIME_TYPES =
  listOf(
    "audio/flac",
    "audio/mpeg",
    "audio/mp4",
    "audio/ogg",
    "audio/aac",
    "audio/webm",
    "audio/x-matroska",
  )
