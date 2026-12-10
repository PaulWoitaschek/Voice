@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.core.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.animateColorScheme
import java.util.concurrent.ConcurrentHashMap

@Composable
fun CoverTheme(
  cover: String?,
  content: @Composable () -> Unit,
) {
  val seed = rememberCoverSeedColor(cover)
  val baseScheme = MaterialTheme.colorScheme
  val targetScheme =
    if (seed != null) {
      val dark = baseScheme.surface.luminance() < 0.5F
      val pureBlack = baseScheme.isPureBlack
      remember(seed, dark, pureBlack) {
        coverColorScheme(seed, dark).let { if (pureBlack) it.withPureBlack() else it }
      }
    } else {
      baseScheme
    }
  MaterialExpressiveTheme(
    colorScheme = animateColorScheme(targetScheme),
    motionScheme = MaterialTheme.motionScheme,
    shapes = MaterialTheme.shapes,
    typography = MaterialTheme.typography,
    content = content,
  )
}

// perf: a scheme takes long enough to drop frames, and screens of one cover often follow each other
private val coverColorSchemes = ConcurrentHashMap<Pair<Color, Boolean>, ColorScheme>()

fun coverColorScheme(
  seed: Color,
  dark: Boolean,
): ColorScheme =
  coverColorSchemes.getOrPut(seed to dark) {
    dynamicColorScheme(
      seedColor = seed,
      isDark = dark,
      style = PaletteStyle.Vibrant,
      specVersion = ColorSpec.SpecVersion.SPEC_2025,
    )
  }

@Composable
fun rememberCoverSeedColor(cover: String?): Color? {
  val seedColors = LocalCoverSeedColors.current
  val seed by
    produceState(initialValue = cover?.let { seedColors?.cached(it) }, cover, seedColors) {
      value = cover?.let { seedColors?.cached(it) }
      if (cover != null && seedColors != null) {
        value = seedColors.load(cover)
      }
    }
  return seed?.takeIf { it.isSpecified }
}
