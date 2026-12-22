package voice.app.navigation

import android.content.Intent
import dev.zacsweers.metro.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import voice.app.BuildConfig
import voice.app.MainActivity
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerLibrary
import voice.core.data.BookId
import voice.core.data.folders.AudiobookFolders
import voice.core.data.isRemote
import voice.core.data.store.CurrentBookStore
import voice.core.freebooks.FreeBookLibrary
import voice.core.playback.PlayerController
import voice.features.onboarding.OnboardingCompletedStore
import voice.navigation.Destination

@Inject
class StartDestinationProvider(
  private val onboardingCompletedStore: OnboardingCompletedStore,
  private val audiobookFolders: AudiobookFolders,
  private val currentBookStore: CurrentBookStore,
  private val playerController: PlayerController,
  private val serverAccount: ServerAccount,
  private val freeBookLibrary: FreeBookLibrary,
  private val serverLibrary: ServerLibrary,
  private val scope: CoroutineScope,
  private val json: Json,
) {

  operator fun invoke(intent: Intent): List<Destination.Compose> {
    debugBackStack(intent)?.let {
      return it
    }

    val showOnboarding = runBlocking { showOnboarding() }
    if (showOnboarding) {
      return listOf(Destination.OnboardingWelcome)
    }

    val goToBook = intent.getBooleanExtra(MainActivity.Companion.NI_GO_TO_BOOK, false)
    if (goToBook) {
      val bookId = runBlocking { currentBookStore.data.first() }
      if (bookId != null) {
        return listOf(Destination.BookOverview, Destination.Playback(bookId))
      }
    }

    if (intent.action == "playCurrent") {
      val bookId = runBlocking { currentBookStore.data.first() }
      if (bookId != null) {
        play(bookId)
        return listOf(Destination.BookOverview, Destination.Playback(bookId))
      }
    }
    return listOf(Destination.BookOverview)
  }

  private fun play(bookId: BookId) {
    if (!bookId.isRemote) {
      playerController.playSelected(bookId)
      return
    }
    scope.launch {
      // product: a server that is slow or away must not hold up playback
      val _ = withTimeoutOrNull(SERVER_PROGRESS_TIMEOUT) { serverLibrary.refreshProgress(bookId) }
      playerController.playSelected(bookId)
    }
  }

  // guard: Lets debug builds start on any screen, see the emulator skill. Release builds ignore it,
  // since the activity is exported.
  private fun debugBackStack(intent: Intent): List<Destination.Compose>? {
    if (!BuildConfig.DEBUG) return null
    val backStack = intent.getStringExtra(MainActivity.DEBUG_BACK_STACK) ?: return null
    return json.decodeFromString<List<Destination.Compose>>(backStack).ifEmpty { null }
  }

  private suspend fun showOnboarding(): Boolean {
    return when {
      onboardingCompletedStore.data.first() -> false
      audiobookFolders.hasAnyFolders() -> false
      serverAccount.isConnected() -> false
      freeBookLibrary.hasBooks.first() -> false
      freeBookLibrary.rssSources.first().isNotEmpty() -> false
      else -> true
    }
  }
}

private val SERVER_PROGRESS_TIMEOUT = 3.seconds
