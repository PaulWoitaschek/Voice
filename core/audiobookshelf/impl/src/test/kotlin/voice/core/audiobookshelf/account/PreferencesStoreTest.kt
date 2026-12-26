package voice.core.audiobookshelf.account

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.download.DownloadStorage

class PreferencesStoreTest {
  @Test
  fun `download changes preserve the device ID and notification choice in the shared file`() =
    runTest {
      val file =
        MemoryDataStore(
          Preferences(downloadStorage = DownloadStorage.SdCard, downloadOverMobileData = true),
        )
      val settings = PreferencesStore(file, backgroundScope)
      assertEquals(DownloadStorage.SdCard, settings.downloadStorage.await())
      assertTrue(settings.downloadOverMobileData.await())

      settings.downloadStorage.value = DownloadStorage.Phone
      val id = settings.getOrCreateDeviceId()
      settings.downloadOverMobileData.value = false
      settings.onAskedForNotifications()
      runCurrent()

      assertEquals(Preferences(deviceId = id, askedForNotifications = true), file.data.first())
      assertFalse(settings.shouldAskForNotifications())
      assertEquals(id, settings.getOrCreateDeviceId())
    }
}
