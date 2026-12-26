package voice.core.data.folders

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.SetSerializer
import voice.core.common.serialization.UriSerializer
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
internal class RootAudiobookFoldersStore(store: Setting<Set<Uri>>) : Setting<Set<Uri>> by store {

  @Inject constructor(factory: SettingFactory) : this(factory.createUriSet("audiobookFolders"))
}

@SingleIn(AppScope::class)
internal class SingleFolderAudiobookFoldersStore(store: Setting<Set<Uri>>) :
  Setting<Set<Uri>> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(factory.createUriSet("SingleFolderAudiobookFolders"))
}

@SingleIn(AppScope::class)
internal class SingleFileAudiobookFoldersStore(store: Setting<Set<Uri>>) :
  Setting<Set<Uri>> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(factory.createUriSet("SingleFileAudiobookFolders"))
}

@SingleIn(AppScope::class)
internal class AuthorAudiobookFoldersStore(store: Setting<Set<Uri>>) : Setting<Set<Uri>> by store {

  @Inject
  constructor(factory: SettingFactory) : this(factory.createUriSet("AuthorAudiobookFolders"))
}

@SingleIn(AppScope::class)
internal class AutoAudiobookFoldersStore(store: Setting<Set<Uri>>) : Setting<Set<Uri>> by store {

  @Inject constructor(factory: SettingFactory) : this(factory.createUriSet("AutoAudiobookFolders"))
}

private fun SettingFactory.createUriSet(name: String): Setting<Set<Uri>> =
  create(
    serializer = SetSerializer(UriSerializer),
    fileName = name,
    defaultValue = emptySet(),
  )
