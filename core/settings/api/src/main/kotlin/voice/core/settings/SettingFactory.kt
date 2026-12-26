package voice.core.settings

import java.io.File
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

interface SettingFactory {
  fun <T> create(
    serializer: KSerializer<T>,
    defaultValue: T,
    fileName: String,
    migrations: List<SettingMigration<T>> = emptyList(),
  ): Setting<T>

  fun int(fileName: String, defaultValue: Int): Setting<Int> =
    create(Int.serializer(), defaultValue, fileName)

  fun boolean(fileName: String, defaultValue: Boolean): Setting<Boolean> =
    create(Boolean.serializer(), defaultValue, fileName)

  fun <T> createJson(
    serializer: KSerializer<T>,
    defaultValue: T,
    json: Json,
    file: () -> File,
  ): Setting<T>
}

interface SettingMigration<T> {
  suspend fun shouldMigrate(currentData: T): Boolean

  suspend fun migrate(currentData: T): T

  suspend fun cleanUp()
}
