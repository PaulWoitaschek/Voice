package voice.features.review

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory
import voice.core.datastore.legacyBooleanMigration

@SingleIn(AppScope::class)
class ReviewPromptStateStore(store: Store<ReviewPromptState>) : Store<ReviewPromptState> by store {

  @Inject
  constructor(
    factory: StoreFactory,
    application: Application,
  ) : this(
    factory.create(
      serializer = ReviewPromptState.serializer(),
      defaultValue = ReviewPromptState(),
      fileName = "reviewPromptState",
      migration =
        legacyBooleanMigration(
          context = application.applicationContext,
          key = "reviewDialogShown",
          sharedPreferences = null,
        ) { current, shown ->
          if (shown) current.copy(done = true) else current
        },
    ),
  )
}
