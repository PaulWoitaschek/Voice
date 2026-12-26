package voice.core.ui

import android.content.SharedPreferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.settings.PrefsDataMigration
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
class GridModeStore(store: Setting<GridMode>) : Setting<GridMode> by store {

  @Inject
  constructor(
    factory: SettingFactory,
    sharedPreferences: SharedPreferences,
  ) : this(
    factory.create(
      GridMode.serializer(),
      GridMode.FOLLOW_DEVICE,
      "gridMode",
      migrations =
        listOf(
          PrefsDataMigration(
            sharedPreferences,
            key = "gridView",
            getFromSharedPreferences = {
              when (sharedPreferences.getString("gridView", null)) {
                "LIST" -> GridMode.LIST
                "GRID" -> GridMode.GRID
                else -> GridMode.FOLLOW_DEVICE
              }
            },
          ),
        ),
    ),
  )
}
