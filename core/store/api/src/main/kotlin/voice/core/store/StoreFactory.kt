package voice.core.store

import java.io.File
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

interface StoreFactory {
  fun <T> create(
    serializer: KSerializer<T>,
    defaultValue: T,
    fileName: String,
    migrations: List<StoreMigration<T>> = emptyList(),
    useDefaultOnReadFailure: Boolean = false,
  ): Store<T>

  fun int(fileName: String, defaultValue: Int): Store<Int> =
    create(Int.serializer(), defaultValue, fileName)

  fun boolean(fileName: String, defaultValue: Boolean): Store<Boolean> =
    create(Boolean.serializer(), defaultValue, fileName)

  fun <T> createJson(
    serializer: KSerializer<T>,
    defaultValue: T,
    json: Json,
    file: () -> File,
  ): Store<T>
}

interface StoreMigration<T> {
  suspend fun shouldMigrate(currentData: T): Boolean

  suspend fun migrate(currentData: T): T

  suspend fun cleanUp()
}
