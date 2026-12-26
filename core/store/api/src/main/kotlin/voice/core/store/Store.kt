package voice.core.store

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface Store<T> {
  val data: Flow<T>
  val value: T

  @IgnorableReturnValue suspend fun updateData(transform: suspend (T) -> T): T
}

fun <T> Store(initial: T): Store<T> =
  object : Store<T> {
    private val state = MutableStateFlow(initial)
    private val mutex = Mutex()
    override val data = state.asStateFlow()
    override val value: T
      get() = state.value

    override suspend fun updateData(transform: suspend (T) -> T): T = mutex.withLock {
      transform(state.value).also { state.value = it }
    }
  }
