package voice.core.ui

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
class ThemeColorSchemeStore(store: Store<ThemeColorScheme>) : Store<ThemeColorScheme> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = ThemeColorScheme.serializer(),
      fileName = "themeColorScheme",
      defaultValue = ThemeColorScheme.VoiceBlue,
    ),
  )
}
