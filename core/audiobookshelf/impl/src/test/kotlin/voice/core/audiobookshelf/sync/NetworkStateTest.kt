package voice.core.audiobookshelf.sync

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NetworkStateTest {

  @Test
  fun `a network that Android doesn't let Voice watch counts as online`() = runTest {
    val connectivityManager =
      mockk<ConnectivityManager> {
        every { activeNetwork } returns null
        every { registerDefaultNetworkCallback(any()) } throws SecurityException()
      }
    val context =
      mockk<Context> {
        every { getSystemService(ConnectivityManager::class.java) } returns connectivityManager
      }

    assertTrue(NetworkState(context).online.first { it })
  }
}
