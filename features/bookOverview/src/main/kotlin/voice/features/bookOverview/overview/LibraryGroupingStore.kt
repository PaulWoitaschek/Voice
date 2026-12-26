package voice.features.bookOverview.overview

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.Serializable
import voice.core.store.Store
import voice.core.store.StoreFactory

@Serializable
enum class LibraryGrouping {
  Series,
  Author,
}

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class LibraryGroupingStore(store: Store<LibraryGrouping>) : Store<LibraryGrouping> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(LibraryGrouping.serializer(), LibraryGrouping.Series, "libraryGrouping"),
  )
}
