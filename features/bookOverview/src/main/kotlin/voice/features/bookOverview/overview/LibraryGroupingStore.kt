package voice.features.bookOverview.overview

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.Serializable
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@Serializable
enum class LibraryGrouping {
  Series,
  Author,
}

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class LibraryGroupingStore(setting: Setting<LibraryGrouping>) :
  Setting<LibraryGrouping> by setting {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(
      serializer = LibraryGrouping.serializer(),
      defaultValue = LibraryGrouping.Series,
      fileName = "libraryGrouping",
    ),
  )
}
