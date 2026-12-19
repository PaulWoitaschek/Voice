package voice.core.playback.session

import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import voice.core.common.rootGraphAs
import voice.core.common.rootGraphIsReady
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.di.PlaybackGraph
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.stats.ListeningSessionRecorder

class PlaybackService : MediaLibraryService() {

  @Inject lateinit var session: MediaLibrarySession

  @Inject lateinit var scope: CoroutineScope

  @Inject lateinit var player: VoicePlayer

  @Inject lateinit var controller: PlayerControllerImpl

  @Inject lateinit var positionUpdater: PositionUpdater

  @Inject lateinit var listeningSessionRecorder: ListeningSessionRecorder

  private var injected = false

  override fun onCreate() {
    super.onCreate()
    // platform: During a backup, Android starts the process without App.onCreate. Voice can't play
    // then.
    if (!rootGraphIsReady) {
      stopSelf()
      return
    }
    rootGraphAs<PlaybackGraph.Provider>().playbackGraphFactory.create(this).inject(this)
    controller.servicePlayer = player
    injected = true
  }

  private fun release() {
    controller.servicePlayer = null
    runBlocking {
      positionUpdater.flushPositionNow()
    }
    positionUpdater.release()
    listeningSessionRecorder.stopped()
    player.release()
    session.release()
    scope.cancel()
  }

  override fun onDestroy() {
    if (injected) {
      release()
    }
    super.onDestroy()
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
    if (injected) session else null
}
