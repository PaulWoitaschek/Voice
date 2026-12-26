package voice.core.data.store

internal typealias Update<T> = suspend (suspend (T) -> T) -> T
