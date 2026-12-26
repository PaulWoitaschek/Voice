package voice.core.ui

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import org.junit.runner.RunWith
import voice.core.settings.ThemeColorScheme

@RunWith(AndroidJUnit4::class)
class ThemeColorSchemeTest {

  private val context: Application = ApplicationProvider.getApplicationContext()

  @Test
  fun `a seed scheme asked for twice is computed once`() {
    val first = themeColorScheme(context, ThemeColorScheme.Lagoon, dark = false)
    val second = themeColorScheme(context, ThemeColorScheme.Lagoon, dark = false)

    assertSame(first, second)
  }

  @Test
  fun `dynamic color is read again each time, so it follows the wallpaper`() {
    val first = themeColorScheme(context, ThemeColorScheme.Dynamic, dark = false)
    val second = themeColorScheme(context, ThemeColorScheme.Dynamic, dark = false)

    assertNotSame(first, second)
  }

  @Test
  fun `pure black dark theme has a black background and keeps the container tones`() {
    val dark = themeColorScheme(context, ThemeColorScheme.Forest, dark = true)
    val pureBlack =
      themeColorScheme(context, ThemeColorScheme.Forest, dark = true, pureBlack = true)

    assertNotEquals(Color.Black, dark.background)
    assertEquals(Color.Black, pureBlack.background)
    assertEquals(dark.surfaceContainer, pureBlack.surfaceContainer)
  }
}
