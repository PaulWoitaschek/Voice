package voice.core.data.folders

import android.net.Uri
import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import voice.core.common.serialization.UriSerializer
import voice.core.datastore.VoiceDataStoreFactory

@Serializable
public enum class FolderContent {
  Book,
  Books,
}

// What each folder in an Auto folder holds. Kept from the first time Voice sees the folder, so new
// files never split or join books. Only the listener changes it.
@SingleIn(AppScope::class)
public class FolderContentStore(store: DataStore<Map<Uri, FolderContent>>) :
  DataStore<Map<Uri, FolderContent>> by store {

  @Inject
  public constructor(
    factory: VoiceDataStoreFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(UriSerializer, FolderContent.serializer()),
      defaultValue = emptyMap(),
      fileName = "folderContents",
    ),
  )
}
