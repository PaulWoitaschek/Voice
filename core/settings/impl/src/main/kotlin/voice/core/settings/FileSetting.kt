package voice.core.settings

import java.io.IOException
import java.time.format.DateTimeParseException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import voice.core.datastore.Store
import voice.core.logging.api.Logger

internal fun <T : Any> Store<T>.loadSetting(scope: CoroutineScope, fallback: T): Setting<T> =
  FileSetting(
    scope = scope,
    defaultValue = fallback,
    read = { data.first() },
    write = { next ->
      val _ = updateData { next }
    },
  )

internal class FileSetting<T : Any>(
  scope: CoroutineScope,
  defaultValue: T,
  read: suspend () -> T,
  write: suspend (T) -> Unit,
) : Setting<T> {
  private val state = MutableStateFlow<T?>(null)
  // order: An explicit edit can equal the fallback after a failed read.
  private val edits = Channel<Unit>(Channel.CONFLATED)
  override val flow = state.asStateFlow()

  override var value: T
    get() = checkNotNull(state.value)
    set(value) {
      state.value = value
      val _ = edits.trySend(Unit)
    }

  init {
    scope.launch {
      val stored = trySettingIO { read() } ?: defaultValue
      // order: A listener can change a setting before the first read finishes.
      state.compareAndSet(null, stored)
      for (edit in edits) {
        val _ = trySettingIO { write(value) }
      }
    }
  }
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
