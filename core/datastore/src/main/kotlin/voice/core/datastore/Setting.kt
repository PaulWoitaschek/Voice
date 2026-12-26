package voice.core.datastore

import androidx.datastore.core.DataStore
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import voice.core.logging.api.Logger

class Setting<T> internal constructor(initial: T) {
  val flow: StateFlow<T>
    field = MutableStateFlow(initial)

  var value: T
    get() = flow.value
    set(value) {
      flow.value = value
    }
}

suspend fun <T : Any> DataStore<T>.loadSetting(scope: CoroutineScope, fallback: T): Setting<T> {
  val setting = Setting(trySettingIO { data.first() } ?: fallback)
  // order: Drop the initial value before a caller can make the first edit.
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    setting.flow.drop(1).collect { next ->
      val _ = trySettingIO { updateData { next } }
    }
  }
  return setting
}

private inline fun <T> trySettingIO(action: () -> T): T? =
  try {
    action()
  } catch (e: IOException) {
    Logger.w(e, "Could not access a setting")
    null
  } catch (e: SerializationException) {
    Logger.w(e, "Could not decode a setting")
    null
  }
