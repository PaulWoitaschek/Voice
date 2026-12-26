package voice.core.data.supporter

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
public class SupporterStatusStore(store: Setting<SupporterStatus>) :
  Setting<SupporterStatus> by store {

  @Inject
  public constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(
      serializer = SupporterStatus.serializer(),
      defaultValue = SupporterStatus(),
      fileName = "supporterStatus",
    ),
  )
}
