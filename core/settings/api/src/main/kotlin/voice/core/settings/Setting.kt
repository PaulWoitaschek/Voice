package voice.core.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

interface Setting<T : Any> {
  var value: T
  val flow: StateFlow<T?>

  suspend fun await(): T = flow.value ?: flow.filterNotNull().first()
}

fun <T : Any> Setting(initial: T): Setting<T> =
  object : Setting<T> {
    private val state = MutableStateFlow(initial)
    override val flow = state.asStateFlow()
    override var value: T
      get() = state.value
      set(value) {
        state.value = value
      }
  }
