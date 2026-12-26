package voice.core.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class Assignment {
  NotAssigned,
  Excluded,
  Control,
  Test,
}

class ExperimentStore(
  val data: Flow<Map<String, Assignment>>,
  private val update: Update<Map<String, Assignment>>,
) {
  suspend fun assignIfUnset(key: String, assignment: Assignment) {
    val _ = update { if (key in it) it else it + (key to assignment) }
  }
}

@Serializable
sealed interface FeatureFlagOverride {
  @Serializable
  @SerialName("voice.core.featureflag.FeatureFlagOverride.BooleanValue")
  data class BooleanValue(val value: Boolean) : FeatureFlagOverride

  @Serializable
  @SerialName("voice.core.featureflag.FeatureFlagOverride.StringValue")
  data class StringValue(val value: String) : FeatureFlagOverride

  @Serializable
  @SerialName("voice.core.featureflag.FeatureFlagOverride.LongValue")
  data class LongValue(val value: Long) : FeatureFlagOverride
}

class FeatureFlagOverridesStore(
  val data: Flow<Map<String, FeatureFlagOverride>>,
  private val update: Update<Map<String, FeatureFlagOverride>>,
) {
  suspend fun put(key: String, value: FeatureFlagOverride): Map<String, FeatureFlagOverride> =
    update {
      it + (key to value)
    }

  suspend fun remove(key: String): Map<String, FeatureFlagOverride> = update { it - key }
}
