package voice.core.datastore

class StoreMigration<T>(
  val shouldMigrate: () -> Boolean,
  val migrate: (T) -> T,
  val cleanUp: () -> Unit,
)
