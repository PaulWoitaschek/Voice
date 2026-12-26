package voice.core.audiobookshelf.account

import androidx.datastore.core.DataStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.download.DownloadStorage

class PreferencesStoreTest {
  @Test
  fun `a failed storage switch leaves the cache on the selected card`() = runTest {
    val cached = MutableStateFlow(Preferences(downloadStorage = DownloadStorage.SdCard))
    val file =
      mockk<DataStore<Preferences>> {
        every { data } returns cached
        coEvery { updateData(any()) } coAnswers
          {
            cached.value = firstArg<suspend (Preferences) -> Preferences>()(cached.value)
            throw IOException()
          }
      }
    val settings = PreferencesStore(file, backgroundScope)
    assertEquals(DownloadStorage.SdCard, settings.downloadStorage.first())
    assertFailsWith<IOException> { settings.setDownloadStorage(DownloadStorage.Phone) }
    assertEquals(DownloadStorage.SdCard, settings.downloadStorage.first())
  }

  @Test
  fun `download changes preserve the device ID and notification choice in the shared file`() =
    runTest {
      val file =
        MemoryDataStore(
          Preferences(downloadStorage = DownloadStorage.SdCard, downloadOverMobileData = true),
        )
      val settings = PreferencesStore(file, backgroundScope)
      assertEquals(DownloadStorage.SdCard, settings.downloadStorage.first())
      assertTrue(settings.downloadOverMobileData.await())

      settings.setDownloadStorage(DownloadStorage.Phone)
      assertEquals(DownloadStorage.Phone, settings.downloadStorage.first())
      val id = settings.getOrCreateDeviceId()
      settings.downloadOverMobileData.value = false
      settings.onAskedForNotifications()
      runCurrent()

      assertEquals(Preferences(deviceId = id, askedForNotifications = true), file.data.first())
      assertFalse(settings.shouldAskForNotifications())
      assertEquals(id, settings.getOrCreateDeviceId())
    }
}
