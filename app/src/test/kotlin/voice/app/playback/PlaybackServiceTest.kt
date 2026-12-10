package voice.app.playback

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zacsweers.metro.createGraphFactory
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import voice.app.di.AppGraph
import voice.core.common.rootGraph
import voice.core.playback.session.PlaybackService

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class PlaybackServiceTest {

  @Test
  fun `the session plays through the same player as the service`() {
    val application = ApplicationProvider.getApplicationContext<Application>()
    rootGraph = createGraphFactory<AppGraph.Factory>().create(application)
    // platform: Robolectric connects bound services without a component name, which crashes the
    // MediaController.
    shadowOf(application)
      .setComponentNameAndServiceForBindService(
        ComponentName(application, PlaybackService::class.java),
        null,
      )

    val service = Robolectric.buildService(PlaybackService::class.java).create().get()

    assertSame(service.player, service.session.player)
  }

  // platform: During a backup, Android starts the process with a plain Application, so App.onCreate
  // never sets the root graph.
  @Test
  fun `the service declines controllers and stops when Android starts it during a backup`() {
    Class.forName("voice.core.common.RootGraphKt")
      .getDeclaredField("rootGraph")
      .apply { isAccessible = true }
      .set(null, null)

    val controller = Robolectric.buildService(PlaybackService::class.java).create()
    val service = controller.get()

    assertTrue(shadowOf(service).isStoppedBySelf)
    assertNull(service.onBind(Intent("android.media.browse.MediaBrowserService")))
    controller.destroy()
  }
}
