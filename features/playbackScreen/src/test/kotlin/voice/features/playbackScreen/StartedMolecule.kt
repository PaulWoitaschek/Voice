package voice.features.playbackScreen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.withCompositionLocal
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

internal fun <T> CoroutineScope.launchStartedMolecule(
  lifecycleOwner: LifecycleOwner = TestLifecycleOwner(),
  body: @Composable () -> T,
): StateFlow<T> =
  launchMolecule(RecompositionMode.Immediate) {
    withCompositionLocal(LocalLifecycleOwner provides lifecycleOwner, body)
  }

internal class TestLifecycleOwner(state: Lifecycle.State = Lifecycle.State.STARTED) :
  LifecycleOwner {
  override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = state }
}
