package voice.features.folderPicker.findBooks

import android.app.Application
import android.net.Uri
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
import voice.core.featureflag.EnumFeatureFlag
import voice.core.featureflag.FeatureFlag
import voice.core.featureflag.FeatureFlagFactory
import voice.core.initializer.AppInitializer
import voice.core.store.Store
import voice.core.store.StoreFactory
import voice.navigation.Destination
import voice.navigation.Origin

@Serializable
enum class FindBooksGroup(val analyticsName: String) {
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
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class FindBooksGroupStore(store: Store<FindBooksGroup?>) : Store<FindBooksGroup?> by store {

  @Inject
  constructor(
    factory: StoreFactory,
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

  // order: Remote Config can reply after the layout sheet opens.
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

// platform: Set the group at each start because Firebase drops user properties without consent.
@ContributesIntoSet(AppScope::class)
@Inject
class FindBooksUserProperty(
  private val analytics: Analytics,
  private val scope: CoroutineScope,
  private val store: FindBooksGroupStore,
) : AppInitializer {

  override fun onAppStart(application: Application) {
    scope.launch {
      val group = store.data.filterNotNull().first()
      if (group != FindBooksGroup.None) {
        analytics.setUserProperty("find_books_group", group.analyticsName)
      }
    }
  }
}
