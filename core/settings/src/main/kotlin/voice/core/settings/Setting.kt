package voice.core.settings

import androidx.datastore.core.DataStore
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import voice.core.logging.api.Logger

interface Setting<T : Any> {
  var value: T
  val flow: StateFlow<T?>

  suspend fun await(): T = flow.value ?: flow.filterNotNull().first()
}

fun <T : Any> Setting(initial: T): Setting<T> = MutableSetting(initial)

private class MutableSetting<T : Any>(initial: T?) : Setting<T> {
  override val flow = MutableStateFlow(initial)
  override var value: T
    get() = checkNotNull(flow.value)
    set(value) {
      flow.value = value
    }
}

internal fun <T : Any> DataStore<T>.loadSetting(scope: CoroutineScope, fallback: T): Setting<T> =
  Setting(
    scope = scope,
    defaultValue = fallback,
    read = { data.first() },
    write = { next ->
      val _ = updateData { next }
    },
  )

fun <T : Any> Setting(
  scope: CoroutineScope,
  defaultValue: T,
  read: suspend () -> T,
  write: suspend (T) -> Unit,
): Setting<T> {
  val setting = MutableSetting<T>(null)
  scope.launch {
    val stored = trySettingIO { read() } ?: defaultValue
    // order: A listener can change a setting before the first read finishes.
    setting.flow.compareAndSet(null, stored)
    setting.flow
      .filterNotNull()
      .dropWhile { it == stored }
      .collect { next ->
        val _ = trySettingIO { write(next) }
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
