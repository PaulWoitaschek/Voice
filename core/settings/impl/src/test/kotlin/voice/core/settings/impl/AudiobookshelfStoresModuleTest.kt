package voice.core.settings.impl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.download.DownloadStorage

@RunWith(AndroidJUnit4::class)
class AudiobookshelfStoresModuleTest {
  @Test
  fun `an upgrade keeps the download choices and the last sync with the server`() = runTest {
    val application = ApplicationProvider.getApplicationContext<Application>()
    val directory = application.filesDir.resolve("audiobookshelf")
    val _ = directory.mkdirs()
    directory
      .resolve("preferences.json")
      .writeText(
        """{"downloadStorage":"SdCard","deviceId":"phone","downloadOverMobileData":true}""",
      )
    directory
      .resolve("syncedProgress.json")
      .writeText(
        """{"book":{"positionMs":15000,"finished":false,"serverLastUpdate":42}}""",
      )
    directory.resolve("syncedBookmarks.json").writeText("""{"book@15000":"Stop"}""")

    val preferences = FilePreferencesStore(application, backgroundScope)
    assertEquals(DownloadStorage.SdCard, preferences.downloadStorage.first())
    assertTrue(preferences.downloadOverMobileData.await())
    assertEquals("phone", preferences.getOrCreateDeviceId())
    assertEquals(
      mapOf("book" to SyncedProgress(15_000, false, 42)),
      AudiobookshelfStoresModule.progress(application).data.first(),
    )
    assertEquals(
      mapOf("book@15000" to "Stop"),
      AudiobookshelfStoresModule.bookmarks(application).data.first(),
    )
  }
}
