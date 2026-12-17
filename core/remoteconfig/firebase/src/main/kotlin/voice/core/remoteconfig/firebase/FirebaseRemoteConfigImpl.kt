package voice.core.remoteconfig.firebase

import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigValue
import com.google.firebase.remoteconfig.get
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import kotlinx.coroutines.tasks.await
import voice.core.logging.api.Logger
import voice.core.remoteconfig.api.RemoteConfig

@ContributesBinding(AppScope::class)
class FirebaseRemoteConfigImpl : RemoteConfig {

  private val firebaseRemoteConfig: FirebaseRemoteConfig = FirebaseRemoteConfig.getInstance()

  override fun boolean(
    key: String,
    defaultValue: Boolean,
  ): Boolean {
    return valueIfRemote(
      key = key,
      default = defaultValue,
      get = FirebaseRemoteConfigValue::asBoolean,
    )
  }

  override fun string(
    key: String,
    defaultValue: String,
  ): String {
    return valueIfRemote(
      key = key,
      default = defaultValue,
      get = FirebaseRemoteConfigValue::asString,
    )
  }

  override fun long(
    key: String,
    defaultValue: Long,
  ): Long {
    return valueIfRemote(
      key = key,
      default = defaultValue,
      get = FirebaseRemoteConfigValue::asLong,
    )
  }

  private fun <T> valueIfRemote(
    key: String,
    default: T,
    get: (FirebaseRemoteConfigValue) -> T,
  ): T {
    val value = firebaseRemoteConfig[key]
    return if (value.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE) {
      get(value)
    } else {
      default
    }
  }

  override fun hasValue(key: String): Boolean {
    val value = firebaseRemoteConfig[key]
    // guard: an empty value in the console is no answer, or it would read as false
    return value.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE && value.asString().isNotEmpty()
  }

  override suspend fun refresh() {
    try {
      firebaseRemoteConfig.fetchAndActivate().await()
    } catch (e: Exception) {
      Logger.w(e, "Can't refresh the remote config")
    }
  }
}
