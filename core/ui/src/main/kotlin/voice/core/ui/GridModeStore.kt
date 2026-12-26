package voice.core.ui

import android.content.SharedPreferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import voice.core.store.PrefsDataMigration
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class GridModeStore(store: Store<GridMode>) : Store<GridMode> by store {

  @Inject
  constructor(
    factory: StoreFactory,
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
