package voice.features.bookOverview.overview

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class ShowNotDownloadedBooksStore(setting: Setting<Boolean>) : Setting<Boolean> by setting {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.boolean("showNotDownloadedBooks", defaultValue = true),
  )
}
