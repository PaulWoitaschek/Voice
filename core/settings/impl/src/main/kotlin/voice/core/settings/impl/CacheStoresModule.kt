package voice.core.settings.impl

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.datastore.StoreFactory
import voice.core.settings.Assignment
import voice.core.settings.AudioSeriesStore
import voice.core.settings.CoverSeedColorsStore
import voice.core.settings.ExperimentStore
import voice.core.settings.FeatureFlagOverride
import voice.core.settings.FeatureFlagOverridesStore
import voice.core.settings.StoredAudioSeries

@BindingContainer
@ContributesTo(AppScope::class)
object CacheStoresModule {

  @Provides
  @SingleIn(AppScope::class)
  fun experiments(factory: StoreFactory): ExperimentStore {
    val store =
      factory.create(
        serializer = MapSerializer(String.serializer(), Assignment.serializer()),
        defaultValue = emptyMap(),
        fileName = "experiments",
      )
    return ExperimentStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun featureFlagOverrides(factory: StoreFactory): FeatureFlagOverridesStore {
    val store =
      factory.create(
        serializer = MapSerializer(String.serializer(), FeatureFlagOverride.serializer()),
        defaultValue = emptyMap(),
        fileName = "featureFlagOverrides",
      )
    return FeatureFlagOverridesStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun coverSeedColors(factory: StoreFactory): CoverSeedColorsStore {
    val store =
      factory.create(
        serializer = MapSerializer(String.serializer(), Int.serializer()),
        defaultValue = emptyMap(),
        fileName = "coverSeedColors",
      )
    return CoverSeedColorsStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun audioSeries(factory: StoreFactory): AudioSeriesStore {
    val store =
      factory.create(
        serializer = MapSerializer(String.serializer(), StoredAudioSeries.serializer()),
        defaultValue = emptyMap(),
        fileName = "audioSeries",
      )
    return AudioSeriesStore(store.data, store::updateData)
  }
}
