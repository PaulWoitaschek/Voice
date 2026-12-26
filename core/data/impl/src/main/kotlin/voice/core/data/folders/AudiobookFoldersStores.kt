package voice.core.data.folders

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.ElementsIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.SetSerializer
import voice.core.common.serialization.UriSerializer
import voice.core.store.Store
import voice.core.store.StoreFactory

@BindingContainer
@ContributesTo(AppScope::class)
public object AudiobookFoldersStores {
  @Provides
  @ElementsIntoSet
  private fun stores(
    root: RootAudiobookFoldersStore,
    folders: SingleFolderAudiobookFoldersStore,
    files: SingleFileAudiobookFoldersStore,
    authors: AuthorAudiobookFoldersStore,
    automatic: AutoAudiobookFoldersStore,
  ): Set<Store<*>> = setOf(root, folders, files, authors, automatic)
}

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
