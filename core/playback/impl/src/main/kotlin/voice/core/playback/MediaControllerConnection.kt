package voice.core.playback

import androidx.media3.session.MediaController
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import voice.core.logging.api.Logger

internal class MediaControllerConnection(
  private val scope: CoroutineScope,
  private val connect: () -> Deferred<MediaController>,
) {

  private var controller: Deferred<MediaController>? = null
  private var releaseJob: Job? = null
  private var commands = 0

  val inUse: Boolean
    get() = commands > 0

  val connected: MediaController?
    get() = controller?.completed()?.takeIf { it.isConnected }

  suspend fun withController(action: suspend (MediaController) -> Unit) {
    releaseJob?.cancel()
    commands++
    try {
      val current = awaitConnect() ?: return
      action(current)
    } finally {
      commands--
      if (!inUse) {
        releaseJob = scope.launch {
          delay(5.seconds)
          release()
        }
      }
    }
  }

  private suspend fun awaitConnect(): MediaController? {
    return try {
      if (controller?.isCompleted == true && connected == null) release()
      val pending = controller ?: connect().also { controller = it }
      pending.await().takeIf { it.isConnected }
    } catch (e: Exception) {
      if (e is CancellationException) currentCoroutineContext().ensureActive()
      Logger.w(e, "Error while connecting to media controller")
      null
    }
  }

  private fun release() {
    val previous = controller ?: return
    controller = null
    previous.cancel()
    previous.completed()?.release()
  }

  private fun Deferred<MediaController>.completed(): MediaController? =
    if (isCompleted && !isCancelled) getCompleted() else null
}
