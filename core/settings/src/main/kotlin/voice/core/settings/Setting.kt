package voice.core.settings

import androidx.datastore.core.DataStore
import java.io.IOException
import java.time.format.DateTimeParseException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import voice.core.logging.api.Logger

interface Setting<T : Any> {
  var value: T
  val flow: StateFlow<T?>

  suspend fun await(): T = flow.value ?: flow.filterNotNull().first()
}

fun <T : Any> Setting(initial: T): Setting<T> = MutableSetting(initial) {}

private class MutableSetting<T : Any>(initial: T?, private val onEdit: () -> Unit) : Setting<T> {
  val state = MutableStateFlow(initial)
  override val flow = state.asStateFlow()
  override var value: T
    get() = checkNotNull(flow.value)
    set(value) {
      state.value = value
      onEdit()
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
  // order: An explicit edit can equal the fallback after a failed read.
  val edits = Channel<Unit>(Channel.CONFLATED)
  val setting =
    MutableSetting<T>(null) {
      val _ = edits.trySend(Unit)
    }
  scope.launch {
    val stored = trySettingIO { read() } ?: defaultValue
    // order: A listener can change a setting before the first read finishes.
    setting.state.compareAndSet(null, stored)
    for (edit in edits) {
      val _ = trySettingIO { write(setting.value) }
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
  } catch (_: IllegalArgumentException) {
    Logger.w("Could not decode a setting")
    null
  } catch (_: DateTimeParseException) {
    Logger.w("Could not decode a time setting")
    null
  }
