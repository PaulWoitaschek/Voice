package voice.core.playback.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo

private const val NETWORK_RETRIES = 6

internal class PlaybackLoadErrorPolicy : DefaultLoadErrorHandlingPolicy(NETWORK_RETRIES) {
  override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
    val error = loadErrorInfo.exception
    val retries =
      when {
        error is InvalidResponseCodeException ->
          when (error.responseCode) {
            501,
            505 -> 0
            408,
            429,
            in 500..599 -> NETWORK_RETRIES
            in 400..499 -> 0
            else -> DEFAULT_MIN_LOADABLE_RETRY_COUNT
          }
        error is HttpDataSourceException &&
          (error.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) ->
          NETWORK_RETRIES
        else -> DEFAULT_MIN_LOADABLE_RETRY_COUNT
      }
    if (loadErrorInfo.errorCount > retries) return C.TIME_UNSET
    return super.getRetryDelayMsFor(loadErrorInfo)
  }
}
