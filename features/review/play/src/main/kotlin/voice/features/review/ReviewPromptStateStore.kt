package voice.features.review

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.io.File
import voice.core.store.Store
import voice.core.store.StoreFactory
import voice.core.store.StoreMigration

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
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
      migrations = listOf(ReviewDialogShownMigration(application)),
    ),
  )
}

/**
 * compat: The prompt used to ask once and remember that it did. Whoever saw it isn't asked again.
 */
private class ReviewDialogShownMigration(application: Application) :
  StoreMigration<ReviewPromptState> {

  private val oldDataStoreFile =
    File(application.applicationContext.filesDir, "datastore/reviewDialogShown")

  override suspend fun shouldMigrate(currentData: ReviewPromptState): Boolean =
    oldDataStoreFile.exists()

  override suspend fun migrate(currentData: ReviewPromptState): ReviewPromptState {
    val shown = oldDataStoreFile.readText().trim().toBooleanStrictOrNull() ?: false
    return if (shown) currentData.copy(done = true) else currentData
  }

  override suspend fun cleanUp() {
    oldDataStoreFile.delete()
  }
}
