package voice.core.featureflag

import kotlin.reflect.KClass
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

inline fun <reified T : Any> MemoryFeatureFlag(
  initialValue: T,
  key: String = "memory_feature_flag",
  description: String = "",
): MemoryFeatureFlag<T> {
  return MemoryFeatureFlag(initialValue, T::class, key, description)
}

class MemoryFeatureFlag<T : Any>(
  initialValue: T,
  override val type: KClass<T>,
  override val key: String = "memory_feature_flag",
  override val description: String = "",
) : FeatureFlag<T> {

  private var withoutOverride = FeatureFlagValue(value = initialValue, source = FlagSource.Default)
  private val state =
    MutableStateFlow(
      FeatureFlagValue(
        value = initialValue,
        source = FlagSource.Default,
      ),
    )

  var value: T
    get() = state.value.value
    set(value) {
      withoutOverride = FeatureFlagValue(value = value, source = FlagSource.Remote)
      if (!state.value.isOverridden) {
        state.value = withoutOverride
      }
    }

  override fun get(): T = state.value.value

  override fun overwrite(value: T) {
    state.value =
      FeatureFlagValue(
        value = value,
        source = FlagSource.Override,
      )
  }

  override fun clearOverwrite() {
    state.value = withoutOverride
  }

  override val flow: Flow<FeatureFlagValue<T>> = state
}
