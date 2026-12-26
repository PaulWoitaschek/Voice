package voice.core.datastore

import kotlinx.coroutines.flow.Flow

interface Store<T> {
  val data: Flow<T>

  @IgnorableReturnValue suspend fun updateData(transform: suspend (T) -> T): T
}
