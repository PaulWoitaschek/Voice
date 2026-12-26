package voice.core.data.folders

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import voice.core.common.serialization.UriSerializer
import voice.core.store.Store
import voice.core.store.StoreFactory

@Serializable
public enum class FolderContent {
  Book,
  Books,
}

// product: Stays as first guessed, so new files never split or join books.
@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
public class FolderContentStore(store: Store<Map<Uri, FolderContent>>) :
  Store<Map<Uri, FolderContent>> by store {

  @Inject
  public constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(UriSerializer, FolderContent.serializer()),
      defaultValue = emptyMap(),
      fileName = "folderContents",
    ),
  )
}
