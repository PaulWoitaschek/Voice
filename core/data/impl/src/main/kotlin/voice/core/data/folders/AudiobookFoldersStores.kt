package voice.core.data.folders

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.SetSerializer
import voice.core.common.serialization.UriSerializer
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory

@SingleIn(AppScope::class)
internal class RootAudiobookFoldersStore(store: Store<Set<Uri>>) : Store<Set<Uri>> by store {

  @Inject constructor(factory: StoreFactory) : this(factory.createUriSet("audiobookFolders"))
}

@SingleIn(AppScope::class)
internal class SingleFolderAudiobookFoldersStore(store: Store<Set<Uri>>) :
  Store<Set<Uri>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(factory.createUriSet("SingleFolderAudiobookFolders"))
}

@SingleIn(AppScope::class)
internal class SingleFileAudiobookFoldersStore(store: Store<Set<Uri>>) : Store<Set<Uri>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(factory.createUriSet("SingleFileAudiobookFolders"))
}

@SingleIn(AppScope::class)
internal class AuthorAudiobookFoldersStore(store: Store<Set<Uri>>) : Store<Set<Uri>> by store {

  @Inject constructor(factory: StoreFactory) : this(factory.createUriSet("AuthorAudiobookFolders"))
}

@SingleIn(AppScope::class)
internal class AutoAudiobookFoldersStore(store: Store<Set<Uri>>) : Store<Set<Uri>> by store {

  @Inject constructor(factory: StoreFactory) : this(factory.createUriSet("AutoAudiobookFolders"))
}

private fun StoreFactory.createUriSet(name: String): Store<Set<Uri>> =
  create(
    serializer = SetSerializer(UriSerializer),
    fileName = name,
    defaultValue = emptySet(),
  )
