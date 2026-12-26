package voice.features.bookOverview

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import voice.core.datastore.Store

internal class MemoryStore<T>(initial: T) : Store<T> {

  private val value = MutableStateFlow(initial)

  override val data: Flow<T>
    get() = value

  override suspend fun updateData(transform: suspend (t: T) -> T): T {
    return value.updateAndGet { transform(it) }
  }
}
