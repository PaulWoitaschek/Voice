package voice.features.folderPicker.findBooks

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import voice.core.analytics.api.Analytics
import voice.core.data.folders.AudiobookFolders
import voice.core.featureflag.Assignment
import voice.core.featureflag.Experiment
import voice.core.featureflag.ExperimentStore
import voice.core.featureflag.FeatureFlag
import voice.core.featureflag.FeatureFlagFactory
import voice.navigation.Destination
import voice.navigation.Origin

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<FeatureFlag<*>>())
class FindBooksFeatureFlag(flag: FeatureFlag<Boolean>) : FeatureFlag<Boolean> by flag {

  @Inject
  constructor(
    factory: FeatureFlagFactory,
  ) : this(
    factory.boolean(
      key = "find_books",
      description = "New listeners in the test add folders without layouts, Voice finds the books.",
    ),
  )
}

@Inject
class FindBooksExperiment(
  flag: FindBooksFeatureFlag,
  store: ExperimentStore,
  private val audiobookFolders: AudiobookFolders,
  private val analytics: Analytics,
) {

  private val experiment = Experiment(flag, store)

  suspend fun destination(
    uri: Uri,
    origin: Origin,
  ): Destination {
    val assignment = experiment.settle(isEligible = { !audiobookFolders.hasAnyFolders() })
    return if (assignment == Assignment.Test) {
      Destination.FindBooks(uri, origin)
    } else {
      Destination.SelectFolderType(uri, origin)
    }
  }

  /**
   * order: Call before the first folder or file is added, as listeners without a group stay without
   * one from then on.
   *
   * @param findsOtherBooks null for a single file, which has no screen that differs.
   */
  suspend fun settle(findsOtherBooks: Boolean?) {
    val isFirst = !audiobookFolders.hasAnyFolders()
    if (findsOtherBooks == null) {
      val _ = experiment.settle(isEligible = { isFirst })
    }
    val group =
      when (experiment.excludeIfNotAssigned()) {
        Assignment.Test -> "test"
        Assignment.Control -> "control"
        Assignment.NotAssigned,
        Assignment.Excluded -> return
      }
    if (isFirst && findsOtherBooks != null) {
      analytics.event(
        "find_books_first_folder",
        mapOf("group" to group, "differs" to findsOtherBooks.toString()),
      )
    }
  }
}
