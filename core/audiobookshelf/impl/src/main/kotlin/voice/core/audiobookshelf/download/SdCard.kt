package voice.core.audiobookshelf.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Environment
import androidx.core.content.ContextCompat
import dev.zacsweers.metro.Inject
import java.io.File
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// product: the folder of Voice on the card needs no permission and goes away with Voice
@Inject
internal class SdCard(private val context: Context) {

  fun folder(): File? =
    context
      .getExternalFilesDirs(null)
      .firstOrNull {
        it != null &&
          Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED &&
          // guard: throws for a card that unmounts during the check
          runCatching { Environment.isExternalStorageRemovable(it) }.getOrDefault(false)
      }
      ?.let { File(it, "audiobookshelf/downloads") }

  val present: Flow<Boolean>
    get() = callbackFlow {
      val receiver =
        object : BroadcastReceiver() {
          override fun onReceive(
            context: Context,
            intent: Intent,
          ) {
            trySend(Unit)
          }
        }
      val filter =
        IntentFilter().apply {
          addAction(Intent.ACTION_MEDIA_MOUNTED)
          addAction(Intent.ACTION_MEDIA_UNMOUNTED)
          addAction(Intent.ACTION_MEDIA_REMOVED)
          addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
          addDataScheme("file")
        }
      ContextCompat.registerReceiver(
        context,
        receiver,
        filter,
        ContextCompat.RECEIVER_NOT_EXPORTED,
      )
      trySend(Unit)
      awaitClose { context.unregisterReceiver(receiver) }
    }
      .map { folder() != null }
      .distinctUntilChanged()
}
