package voice.features.folderPicker.findBooks

import android.app.Application
import android.net.Uri
import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import voice.core.analytics.api.Analytics
import voice.core.data.folders.AudiobookFolders
import voice.core.datastore.VoiceDataStoreFactory
import voice.core.featureflag.EnumFeatureFlag
import voice.core.featureflag.FeatureFlag
import voice.core.featureflag.FeatureFlagFactory
import voice.core.initializer.AppInitializer
import voice.navigation.Destination
import voice.navigation.Origin

@Serializable
enum class FindBooksGroup(val analyticsName: String) {
  // no answer from the remote config in time, or folders from before the test
  None("none"),
  Layouts("layouts"),
  FindBooks("find_books"),
}

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<FeatureFlag<*>>())
class FindBooksFeatureFlag(flag: FeatureFlag<FindBooksGroup>) :
  EnumFeatureFlag<FindBooksGroup>, FeatureFlag<FindBooksGroup> by flag {

  override val entries: List<FindBooksGroup> = FindBooksGroup.entries

  @Inject
  constructor(
    factory: FeatureFlagFactory,
  ) : this(
    factory.enum(
      key = "find_books",
      description =
        "The group of a new listener: FindBooks adds folders without layouts, Voice finds the books.",
      defaultValue = FindBooksGroup.None,
      entries = FindBooksGroup.entries,
    ),
  )
}

@SingleIn(AppScope::class)
class FindBooksGroupStore(store: DataStore<FindBooksGroup?>) : DataStore<FindBooksGroup?> by store {

  @Inject
  constructor(
    factory: VoiceDataStoreFactory,
  ) : this(
    factory.create(
      serializer = FindBooksGroup.serializer().nullable,
      fileName = "findBooksGroup",
      defaultValue = null,
    ),
  )
}

@Inject
class FindBooksExperiment(
  private val flag: FindBooksFeatureFlag,
  private val store: FindBooksGroupStore,
  private val audiobookFolders: AudiobookFolders,
  private val analytics: Analytics,
) {

  suspend fun group(): FindBooksGroup {
    val flag = flag.flow.first()
    // the developer settings pick the group, also for a listener who has one
    if (flag.isOverridden) return flag.value
    return store.data.first()
      ?: if (audiobookFolders.hasAnyFolders()) FindBooksGroup.None else flag.value
  }

  suspend fun destination(
    uri: Uri,
    origin: Origin,
  ): Destination {
    return if (group() == FindBooksGroup.FindBooks) {
      Destination.FindBooks(uri, origin)
    } else {
      Destination.SelectFolderType(uri, origin)
    }
  }

  /**
   * Call before the first folder or file is added, as the group stays from then on.
   *
   * @param preview whether the listener adds the folder in the preview, null for a single file.
   *   Remote Config can answer while they look at the layouts, so the screen they saw decides.
   */
  suspend fun settle(
    findsOtherBooks: Boolean?,
    preview: Boolean?,
  ) {
    if (store.data.first() != null) return
    val group =
      group().takeIf { preview == null || preview == (it == FindBooksGroup.FindBooks) }
        ?: FindBooksGroup.None
    val _ = store.updateData { it ?: group }
    if (group != FindBooksGroup.None && findsOtherBooks != null) {
      analytics.event(
        "find_books_first_folder",
        mapOf("group" to group.analyticsName, "differs" to findsOtherBooks.toString()),
      )
    }
  }
}

// set at every start, as Firebase drops user properties while the listener hasn't agreed to
// analytics
@ContributesIntoSet(AppScope::class)
@Inject
class FindBooksUserProperty(
  private val analytics: Analytics,
  private val scope: CoroutineScope,
  private val store: FindBooksGroupStore,
) : AppInitializer {

  override fun onAppStart(application: Application) {
    scope.launch {
      store.data.filterNotNull().collect { group ->
        if (group != FindBooksGroup.None) {
          analytics.setUserProperty("find_books_group", group.analyticsName)
        }
      }
    }
  }
}
