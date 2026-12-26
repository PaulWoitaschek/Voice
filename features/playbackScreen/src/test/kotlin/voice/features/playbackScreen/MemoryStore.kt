package voice.features.playbackScreen

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet

class MemoryStore<T>(initial: T) {

  private val value = MutableStateFlow(initial)

  val data: Flow<T>
    get() = value

  @IgnorableReturnValue
  suspend fun updateData(transform: suspend (t: T) -> T): T {
    return value.updateAndGet { transform(it) }
  }
}
