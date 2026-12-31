package voice.app

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import voice.navigation.Destination
import voice.navigation.Destination.FreeBooks
import voice.navigation.Origin

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TransitionsTest {

  @Test
  fun `the bottom bar stays in place when switching tabs in either direction`() {
    val discover = FreeBooks(Origin.Default, FreeBooks.Entry.Tab)
    assertTrue(shouldCrossfade(Destination.BookOverview, discover))
    assertTrue(shouldCrossfade(discover, Destination.BookOverview))
  }

  @Test
  fun `opening the catalog or using the settings shortcut keeps the detail transition`() {
    val settings = FreeBooks(Origin.Default, FreeBooks.Entry.Settings)
    assertFalse(shouldCrossfade(Destination.Settings, settings))
    assertFalse(shouldCrossfade(Destination.BookOverview, FreeBooks(Origin.Default)))
  }
}
