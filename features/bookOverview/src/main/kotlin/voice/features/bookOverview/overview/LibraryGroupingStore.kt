package voice.features.bookOverview.overview

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.Serializable
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@Serializable
enum class LibraryGrouping {
  Series,
  Author,
}

@SingleIn(AppScope::class)
class LibraryGroupingStore(store: Setting<LibraryGrouping>) : Setting<LibraryGrouping> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(LibraryGrouping.serializer(), LibraryGrouping.Series, "libraryGrouping"),
  )
}
