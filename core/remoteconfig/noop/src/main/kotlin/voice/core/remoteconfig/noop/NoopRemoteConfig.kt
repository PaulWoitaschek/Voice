package voice.core.remoteconfig.noop

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import voice.core.remoteconfig.api.RemoteConfig

@ContributesBinding(AppScope::class)
class NoopRemoteConfig : RemoteConfig {

  override fun boolean(
    key: String,
    defaultValue: Boolean,
  ): Boolean = defaultValue

  override fun string(
    key: String,
    defaultValue: String,
  ): String = defaultValue

  override fun long(
    key: String,
    defaultValue: Long,
  ): Long = defaultValue

  override fun hasValue(key: String): Boolean = false

  override suspend fun refresh() {}
}
