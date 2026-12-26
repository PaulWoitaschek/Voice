package voice.core.ui

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Setting<*>>())
class GridModeStore(setting: Setting<GridMode>) : Setting<GridMode> by setting {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.fromLegacyString(
      serializer = GridMode.serializer(),
      defaultValue = GridMode.FOLLOW_DEVICE,
      fileName = "gridMode",
      legacyKey = "gridView",
    ) {
      when (it) {
        "LIST" -> GridMode.LIST
        "GRID" -> GridMode.GRID
        else -> GridMode.FOLLOW_DEVICE
      }
    },
  )
}
