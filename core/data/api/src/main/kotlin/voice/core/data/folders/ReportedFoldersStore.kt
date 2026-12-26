package voice.core.data.folders

import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import voice.core.data.store.Update

public class ReportedFoldersStore(
  private val data: Flow<Set<Uri>>,
  private val update: Update<Set<Uri>>,
) {
  public suspend fun wasReported(uri: Uri): Boolean = uri in data.first()

  public suspend fun markReported(uri: Uri) {
    val _ = update { it + uri }
  }
}
