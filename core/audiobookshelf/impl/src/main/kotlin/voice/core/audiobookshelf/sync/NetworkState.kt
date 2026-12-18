package voice.core.audiobookshelf.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.content.getSystemService
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import voice.core.logging.api.Logger

@Inject
internal class NetworkState(private val context: Context) {

  val online: Flow<Boolean>
    get() {
      val connectivityManager =
        context.getSystemService<ConnectivityManager>() ?: return flowOf(true)
      return callbackFlow {
        trySend(connectivityManager.activeNetwork != null)
        val callback =
          object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
              trySend(true)
            }

            override fun onLost(network: Network) {
              trySend(false)
            }
          }
        val registered =
          try {
            connectivityManager.registerDefaultNetworkCallback(callback)
            true
          } catch (e: RuntimeException) {
            // platform: Android 11 can throw a SecurityException here, and an app with too many
            // callbacks gets a TooManyRequestsException
            Logger.w(e, "Could not watch the network")
            trySend(true)
            false
          }
        awaitClose { if (registered) connectivityManager.unregisterNetworkCallback(callback) }
      }
        .distinctUntilChanged()
    }
}
