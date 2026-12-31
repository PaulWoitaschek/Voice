package voice.core.freebooks

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import voice.core.audiobookshelf.ServerAccount
import voice.core.data.folders.AudiobookFolders
import voice.core.data.repo.BookContentRepo
import voice.core.featureflag.Assignment
import voice.core.featureflag.Experiment
import voice.core.featureflag.ExperimentStore
import voice.core.featureflag.FeatureFlag
import voice.core.featureflag.FeatureFlagFactory

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<FeatureFlag<*>>())
class FreeBooksFeatureFlag(flag: FeatureFlag<Boolean>) : FeatureFlag<Boolean> by flag {

  @Inject
  constructor(
    factory: FeatureFlagFactory,
  ) : this(
    factory.boolean(
      key = "free_audiobooks",
      description = "New listeners in the test can find free audio series and add RSS feeds.",
    ),
  )
}

@Inject
class FreeBooksExperiment(
  flag: FreeBooksFeatureFlag,
  store: ExperimentStore,
  private val audiobookFolders: AudiobookFolders,
  private val serverAccount: ServerAccount,
  private val contentRepo: BookContentRepo,
) {

  private val experiment = Experiment(flag, store)

  val inTestGroup: Flow<Boolean> =
    experiment.assignment.map { it == Assignment.Test }.distinctUntilChanged()

  /**
   * order: Call when the screen that adds books opens, before it reads [inTestGroup]. The group
   * stays from then on.
   */
  suspend fun settle() {
    val _ = experiment.settle(isEligible = ::isNewListener)
  }

  private suspend fun isNewListener(): Boolean =
    !audiobookFolders.hasAnyFolders() &&
      !serverAccount.isConnected() &&
      contentRepo.all().none { it.isActive }
}
