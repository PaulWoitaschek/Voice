package voice.core.remoteconfig.api

interface RemoteConfig {
  fun string(
    key: String,
    defaultValue: String,
  ): String

  suspend fun refresh()
}
