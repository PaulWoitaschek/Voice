package voice.features.bookOverview.overview

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.SetSerializer
import voice.core.data.Book
import voice.core.data.isIn
import voice.core.data.isRemote
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@Serializable
sealed interface LibrarySource {

  @Serializable @SerialName("folder") data class Folder(val uri: String) : LibrarySource

  @Serializable
  @SerialName("serverLibrary")
  data class ServerLibrary(val id: String) : LibrarySource
}

@SingleIn(AppScope::class)
class HiddenSourcesStore(store: Setting<Set<LibrarySource>>) :
  Setting<Set<LibrarySource>> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(
      serializer = SetSerializer(LibrarySource.serializer()),
      defaultValue = emptySet(),
      fileName = "hiddenLibrarySources",
    ),
  )
}

internal fun Book.source(folders: List<Uri>): LibrarySource? {
  return if (id.isRemote) {
    content.serverLibraryId?.let(LibrarySource::ServerLibrary)
  } else {
    folders.firstOrNull { id.isIn(it) }?.let { LibrarySource.Folder(it.toString()) }
  }
}
