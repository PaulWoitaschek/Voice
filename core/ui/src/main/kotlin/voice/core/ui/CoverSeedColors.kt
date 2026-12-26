@file:Suppress("ComposeCompositionLocalUsage")

package voice.core.ui

import android.app.Application
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.core.net.toUri
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.materialkolor.ktx.themeColorOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import voice.core.logging.api.Logger

val LocalCoverSeedColors = staticCompositionLocalOf<CoverSeedColors?> { null }

/**
 * ux: The theme seed colors extracted from covers, keyed by cover url.
 *
 * They are persisted, so after a restart a cover is themed from its very first frame instead of
 * showing the default colors while it is analyzed again. Covers are stored under unique file names,
 * so a changed cover always gets a new key.
 */
@SingleIn(AppScope::class)
@Inject
class CoverSeedColors(
  private val application: Application,
  private val store: CoverSeedColorsStore,
  private val scope: CoroutineScope,
) {

  private val memory = ConcurrentHashMap<String, Color>()

  private val restored =
    scope.async(start = CoroutineStart.LAZY) {
      val colors =
        try {
          store.data.first()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // guard: only a cache: without it, covers are just analyzed again
          Logger.w(e, "Can't restore the cover colors")
          emptyMap()
        }
      colors.forEach { (cover, argb) ->
        memory.putIfAbsent(cover, if (argb == NO_COLOR) Color.Unspecified else Color(argb))
      }
      scope.launch(Dispatchers.IO) {
        persist { stored -> stored.filterKeys(::coverExists) }
      }
    }

  /**
   * ux: Loads the colors of earlier sessions. Await this before showing covers to avoid a color
   * flash.
   */
  suspend fun restore() {
    restored.await()
  }

  fun cached(cover: String): Color? = memory[cover]

  suspend fun load(cover: String): Color? {
    restore()
    memory[cover]?.let {
      return it
    }
    val request =
      ImageRequest.Builder(application)
        .data(cover)
        .size(128)
        .allowHardware(false)
        // platform: its key would be the full size cover's, which this small software bitmap would
        // replace
        .memoryCachePolicy(CachePolicy.DISABLED)
        .build()
    val result = application.imageLoader.execute(request) as? SuccessResult ?: return null
    val color =
      withContext(Dispatchers.Default) {
        result.image.toBitmap().asImageBitmap().themeColorOrNull()
      } ?: Color.Unspecified
    memory[cover] = color
    scope.launch {
      persist { stored ->
        stored + (cover to if (color.isSpecified) color.toArgb() else NO_COLOR)
      }
    }
    return color
  }

  private suspend fun persist(transform: (Map<String, Int>) -> Map<String, Int>) {
    try {
      store.updateData(transform)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // guard: e.g. a full disk; the colors stay in memory for this session
      Logger.w(e, "Can't persist the cover colors")
    }
  }

  private fun coverExists(cover: String): Boolean {
    val uri = cover.toUri()
    val path = uri.path
    return uri.scheme != "file" || path == null || File(path).exists()
  }
}

// guard: theme colors are opaque, so fully transparent black can't collide with an extracted color
private const val NO_COLOR = 0
