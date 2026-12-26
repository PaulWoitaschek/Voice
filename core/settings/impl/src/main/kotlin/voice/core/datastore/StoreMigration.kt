package voice.core.datastore

internal class StoreMigration<T>(
  val shouldMigrate: () -> Boolean,
  val migrate: (T) -> T,
  val cleanUp: () -> Unit,
)
