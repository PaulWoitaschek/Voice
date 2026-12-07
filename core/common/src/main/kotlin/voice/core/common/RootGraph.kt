package voice.core.common

lateinit var rootGraph: Any

val rootGraphIsReady: Boolean
  get() = ::rootGraph.isInitialized

inline fun <reified T> rootGraphAs(): T = rootGraph as T
