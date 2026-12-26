package voice.core.playback

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.store.impl.AndroidXStoreFactory

@RunWith(AndroidJUnit4::class)
class PlaybackStoreMigrationTest {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val sharedPreferences: SharedPreferences =
    application.getSharedPreferences("prefs", Context.MODE_PRIVATE)
  private val factory = AndroidXStoreFactory(Json.Default, application)

  @Test
  fun `a saved skip interval is ready before the next button press`() = runTest {
    val store = SeekTimeStore(factory, sharedPreferences)
    store.load()
    store.updateData { 17.seconds }
    assertEquals(17.seconds, store.value)
    assertEquals("17", application.filesDir.resolve("datastore/seekTime").readText())
  }

  @Test
  fun `an unreadable interval uses the default without overwriting the file and retries later`() =
    runTest {
      val file = application.filesDir.resolve("datastore/autoRewind")
      file.parentFile!!.mkdirs()
      file.writeText("broken")
      val store = AutoRewindAmountStore(factory, sharedPreferences)
      assertEquals(2.seconds, store.data.first())
      assertEquals("broken", file.readText())
      file.writeText("5")
      store.load()
      assertEquals(5.seconds, store.value)
    }

  @Test
  fun `seekTime migrates from SharedPreferences and cleans up`() = runTest {
    sharedPreferences.edit { putInt("SEEK_TIME", 15) }

    assertEquals(
      expected = 15.seconds,
      actual = SeekTimeStore(factory, sharedPreferences).data.first(),
    )
    assertEquals(expected = false, actual = sharedPreferences.contains("SEEK_TIME"))
  }

  @Test
  fun `autoRewind migrates from SharedPreferences and cleans up`() = runTest {
    sharedPreferences.edit { putInt("AUTO_REWIND", 5) }

    assertEquals(
      expected = 5.seconds,
      actual = AutoRewindAmountStore(factory, sharedPreferences).data.first(),
    )
    assertEquals(expected = false, actual = sharedPreferences.contains("AUTO_REWIND"))
  }

  @Test
  fun `defaults are used when SharedPreferences empty`() = runTest {
    assertEquals(
      expected = 20.seconds,
      actual = SeekTimeStore(factory, sharedPreferences).data.first(),
    )
    assertEquals(
      expected = 2.seconds,
      actual = AutoRewindAmountStore(factory, sharedPreferences).data.first(),
    )
  }

  @Test
  fun `each store migrates only its own key`() = runTest {
    sharedPreferences.edit {
      putInt("SEEK_TIME", 15)
      putInt("AUTO_REWIND", 5)
    }

    assertEquals(
      expected = 15.seconds,
      actual = SeekTimeStore(factory, sharedPreferences).data.first(),
    )
    assertEquals(expected = 5, actual = sharedPreferences.getInt("AUTO_REWIND", 0))

    assertEquals(
      expected = 5.seconds,
      actual = AutoRewindAmountStore(factory, sharedPreferences).data.first(),
    )
    assertEquals(expected = false, actual = sharedPreferences.contains("SEEK_TIME"))
    assertEquals(expected = false, actual = sharedPreferences.contains("AUTO_REWIND"))
  }

  @Test
  fun `migration is skipped when unrelated key present`() = runTest {
    sharedPreferences.edit { putInt("OTHER_KEY", 50) }

    assertEquals(
      expected = 20.seconds,
      actual = SeekTimeStore(factory, sharedPreferences).data.first(),
    )
    assertEquals(expected = true, actual = sharedPreferences.contains("OTHER_KEY"))
  }
}
