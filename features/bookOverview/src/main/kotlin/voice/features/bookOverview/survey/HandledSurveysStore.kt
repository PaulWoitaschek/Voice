package voice.features.bookOverview.survey

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory

@SingleIn(AppScope::class)
class HandledSurveysStore(store: Store<Map<String, Long>>) : Store<Map<String, Long>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(String.serializer(), Long.serializer()),
      defaultValue = emptyMap(),
      fileName = "handledSurveys",
    ),
  )
}
