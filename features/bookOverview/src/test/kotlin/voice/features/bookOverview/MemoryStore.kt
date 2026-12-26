package voice.features.bookOverview

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet

internal class MemoryStore<T>(initial: T) {

  private val value = MutableStateFlow(initial)

  val data: Flow<T>
    get() = value

  @IgnorableReturnValue
  suspend fun updateData(transform: suspend (t: T) -> T): T {
    return value.updateAndGet { transform(it) }
  }
}
