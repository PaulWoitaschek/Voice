package voice.core.freebooks

import android.app.Application
import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.ServerAccount
import voice.core.data.folders.AudiobookFolders
import voice.core.data.repo.BookContentRepo
import voice.core.datastore.VoiceDataStoreFactory
import voice.core.featureflag.EnumFeatureFlag
import voice.core.featureflag.FeatureFlag
import voice.core.featureflag.FeatureFlagFactory
import voice.core.initializer.AppInitializer

@Serializable
enum class FreeBooksGroup(val analyticsName: String) {
  // product: a listener who had books before the test started is in no group
  None("none"),
  Control("control"),
  Test("test"),
}

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<FeatureFlag<*>>())
class FreeBooksFeatureFlag(flag: FeatureFlag<FreeBooksGroup>) :
  EnumFeatureFlag<FreeBooksGroup>, FeatureFlag<FreeBooksGroup> by flag {

  override val entries: List<FreeBooksGroup> = FreeBooksGroup.entries

  @Inject
  constructor(
    factory: FeatureFlagFactory,
  ) : this(
    factory.enum(
      key = "free_audiobooks",
      description = "The group of a new listener: Test offers free audiobooks to listeners.",
      defaultValue = FreeBooksGroup.None,
      entries = FreeBooksGroup.entries,
    ),
  )
}

@SingleIn(AppScope::class)
class FreeBooksGroupStore(store: DataStore<FreeBooksGroup?>) : DataStore<FreeBooksGroup?> by store {

  @Inject
  constructor(
    factory: VoiceDataStoreFactory,
  ) : this(
    factory.create(
      serializer = FreeBooksGroup.serializer().nullable,
      fileName = "freeBooksGroup",
      defaultValue = null,
    ),
  )
}

@Inject
class FreeBooksExperiment(
  private val flag: FreeBooksFeatureFlag,
  private val store: FreeBooksGroupStore,
  private val audiobookFolders: AudiobookFolders,
  private val serverAccount: ServerAccount,
  private val contentRepo: BookContentRepo,
) {

  val inTestGroup: Flow<Boolean> =
    combine(flag.flow, store.data) { flag, group ->
        (if (flag.isOverridden) flag.value else group) == FreeBooksGroup.Test
      }
      .distinctUntilChanged()

  /**
   * order: Call when the screen that adds books opens, before it reads [inTestGroup]. The group
   * stays from then on.
   */
  suspend fun settle() {
    if (store.data.first() != null) return
    val group =
      if (isNewListener()) {
        // product: None can mean that the remote config did not answer yet, so a new listener
        // gets the next try
        flag.get().takeUnless { it == FreeBooksGroup.None } ?: return
      } else {
        FreeBooksGroup.None
      }
    val _ = store.updateData { it ?: group }
  }

  private suspend fun isNewListener(): Boolean =
    !audiobookFolders.hasAnyFolders() &&
      !serverAccount.isConnected() &&
      contentRepo.all().none { it.isActive }
}

// platform: at every start, as Firebase drops user properties without analytics consent
@ContributesIntoSet(AppScope::class)
@Inject
class FreeBooksUserProperty(
  private val analytics: Analytics,
  private val scope: CoroutineScope,
  private val store: FreeBooksGroupStore,
) : AppInitializer {

  override fun onAppStart(application: Application) {
    scope.launch {
      store.data.filterNotNull().collect { group ->
        if (group != FreeBooksGroup.None) {
          analytics.setUserProperty("free_audiobooks_group", group.analyticsName)
        }
      }
    }
  }
}
