package voice.features.bookOverview.overview

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.SetSerializer
import voice.core.data.Book
import voice.core.data.isIn
import voice.core.data.isRemote
import voice.core.data.rssFeedId
import voice.core.store.Store
import voice.core.store.StoreFactory

@Serializable
sealed interface LibrarySource {

  @Serializable @SerialName("folder") data class Folder(val uri: String) : LibrarySource

  @Serializable
  @SerialName("serverLibrary")
  data class ServerLibrary(val id: String) : LibrarySource

  @Serializable @SerialName("rssFeed") data class RssFeed(val id: String) : LibrarySource
}

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class HiddenSourcesStore(store: Store<Set<LibrarySource>>) : Store<Set<LibrarySource>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = SetSerializer(LibrarySource.serializer()),
      defaultValue = emptySet(),
      fileName = "hiddenLibrarySources",
    ),
  )
}

internal fun Book.source(folders: List<Uri>): LibrarySource? {
  id.rssFeedId?.let {
    return LibrarySource.RssFeed(it)
  }
  return if (id.isRemote) {
    content.serverLibraryId?.let(LibrarySource::ServerLibrary)
  } else {
    folders.firstOrNull { id.isIn(it) }?.let { LibrarySource.Folder(it.toString()) }
  }
}
