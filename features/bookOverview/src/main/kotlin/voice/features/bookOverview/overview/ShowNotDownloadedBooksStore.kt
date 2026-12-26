package voice.features.bookOverview.overview

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
class ShowNotDownloadedBooksStore(store: Setting<Boolean>) : Setting<Boolean> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.boolean("showNotDownloadedBooks", defaultValue = true),
  )
}
