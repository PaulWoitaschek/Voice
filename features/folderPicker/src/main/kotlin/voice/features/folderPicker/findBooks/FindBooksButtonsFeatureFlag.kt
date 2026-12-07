package voice.features.folderPicker.findBooks

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import voice.core.featureflag.FeatureFlag
import voice.core.featureflag.FeatureFlagFactory

// Temporary, to try both ways to split and join on a phone. One of them goes away.
@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<FeatureFlag<*>>())
class FindBooksButtonsFeatureFlag(flag: FeatureFlag<Boolean>) : FeatureFlag<Boolean> by flag {

  @Inject
  constructor(
    factory: FeatureFlagFactory,
  ) : this(
    factory.boolean(
      key = "find_books_preview_buttons",
      description =
        "The rows of the found books have Split and Join buttons, in place of a tap that opens a sheet.",
    ),
  )
}
