package voice.features.bookOverview.survey

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.settings.Setting
import voice.core.settings.SettingFactory

@SingleIn(AppScope::class)
class HandledSurveysStore(store: Setting<Map<String, Long>>) : Setting<Map<String, Long>> by store {

  @Inject
  constructor(
    factory: SettingFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(String.serializer(), Long.serializer()),
      defaultValue = emptyMap(),
      fileName = "handledSurveys",
    ),
  )
}
