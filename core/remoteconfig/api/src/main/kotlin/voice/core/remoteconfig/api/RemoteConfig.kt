package voice.core.remoteconfig.api

interface RemoteConfig {
  fun boolean(
    key: String,
    defaultValue: Boolean = false,
  ): Boolean

  fun string(
    key: String,
    defaultValue: String,
  ): String

  fun long(
    key: String,
    defaultValue: Long,
  ): Long

  fun hasValue(key: String): Boolean

  suspend fun refresh()
}
