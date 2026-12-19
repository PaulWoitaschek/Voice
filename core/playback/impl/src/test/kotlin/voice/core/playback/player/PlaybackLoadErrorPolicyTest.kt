package voice.core.playback.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackLoadErrorPolicyTest {
  private val policy = PlaybackLoadErrorPolicy()
  private val spec = DataSpec(Uri.EMPTY)

  @Test
  fun `a timeout gets six retries with increasing delays`() {
    val error =
      HttpDataSourceException.createForIOException(
        SocketTimeoutException(),
        spec,
        HttpDataSourceException.TYPE_READ,
      )
    assertEquals(6, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
    assertEquals(
      listOf(0L, 1000L, 2000L, 3000L, 4000L, 5000L, C.TIME_UNSET),
      (1..7).map { delay(error, it) },
    )
  }

  @Test
  fun `a dropped connection gets six retries during playback`() {
    val error =
      HttpDataSourceException.createForIOException(
        SocketException("Connection reset"),
        spec,
        HttpDataSourceException.TYPE_READ,
      )
    assertEquals(5000L, delay(error, 6))
    assertEquals(C.TIME_UNSET, delay(error, 7))
  }

  @Test
  fun `only temporary HTTP failures get extra retries`() {
    for (code in listOf(408, 429, 500, 502, 503, 504)) {
      assertEquals(5000L, delay(response(code), 6))
      assertEquals(C.TIME_UNSET, delay(response(code), 7))
    }
    for (code in listOf(401, 403, 404, 410, 501, 505)) {
      assertEquals(C.TIME_UNSET, delay(response(code), 1))
    }
  }

  @Test
  fun `local errors get no extra retries`() {
    assertEquals(C.TIME_UNSET, delay(FileNotFoundException(), 1))
    assertEquals(2000L, delay(IOException(), 3))
    assertEquals(C.TIME_UNSET, delay(IOException(), 4))
  }

  private fun response(code: Int) =
    InvalidResponseCodeException(code, null, null, emptyMap(), spec, byteArrayOf())

  private fun delay(error: IOException, count: Int) =
    policy.getRetryDelayMsFor(
      LoadErrorInfo(LoadEventInfo(0, spec, 0), MediaLoadData(C.DATA_TYPE_MEDIA), error, count),
    )
}
