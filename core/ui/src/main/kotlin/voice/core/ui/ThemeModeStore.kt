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
class ThemeModeStore(setting: Setting<ThemeMode>) : Setting<ThemeMode> by setting {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.fromLegacyBoolean(
      serializer = ThemeMode.serializer(),
      fileName = "themeMode",
      defaultValue = ThemeMode.FollowSystem,
      legacyKey = "darkTheme",
    ) {
      if (it) ThemeMode.Dark else ThemeMode.Light
    },
  )
}
