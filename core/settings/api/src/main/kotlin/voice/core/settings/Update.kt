package voice.core.settings

internal typealias Update<T> = suspend (suspend (T) -> T) -> T
