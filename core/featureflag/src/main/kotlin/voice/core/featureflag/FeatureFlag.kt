package voice.core.featureflag

import kotlin.reflect.KClass
import kotlinx.coroutines.flow.Flow

enum class FlagSource {
  Override,
  Remote,
  Default,
}

data class FeatureFlagValue<T : Any>(
  val value: T,
  val source: FlagSource,
) {
  val isOverridden: Boolean
    get() = source == FlagSource.Override
}

interface FeatureFlag<T : Any> {
  val key: String
  val description: String

  fun get(): T

  val flow: Flow<FeatureFlagValue<T>>

  val type: KClass<T>

  fun overwrite(value: T)

  fun clearOverwrite()
}

interface EnumFeatureFlag<E : Enum<E>> : FeatureFlag<E> {
  val entries: List<E>
}
