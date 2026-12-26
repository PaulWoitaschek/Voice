package voice.core.playback

import java.io.IOException
import kotlin.time.Duration
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import voice.core.logging.api.Logger
import voice.core.store.Store

sealed class PlaybackIntervalStore(
  private val store: Store<Duration>,
  private val defaultValue: Duration,
) : Store<Duration> {
  private val mutex = Mutex()
  private val current = MutableStateFlow<Duration?>(null)

  val value: Duration
    get() = current.value ?: defaultValue

  override val data: Flow<Duration> = current.onStart { load() }.map { it ?: defaultValue }

  suspend fun load() {
    if (current.value != null) return
    mutex.withLock {
      if (current.value != null) return
      try {
        current.value = store.data.first()
      } catch (e: IOException) {
        Logger.w(e, "Could not read playback interval")
      } catch (e: SerializationException) {
        Logger.w(e, "Could not decode playback interval")
      }
    }
  }

  // order: A collector can still see the previous interval when the next button press arrives.
  override suspend fun updateData(transform: suspend (Duration) -> Duration): Duration =
    mutex.withLock {
      store.updateData(transform).also { current.value = it }
    }
}
