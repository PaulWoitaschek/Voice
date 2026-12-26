package voice.core.datastore

import android.app.Application
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import dev.zacsweers.metro.Inject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Inject
class StoreFactory(
  private val json: Json,
  private val context: Application,
) {
  fun <T> create(
    serializer: KSerializer<T>,
    defaultValue: T,
    fileName: String,
    migration: StoreMigration<T>? = null,
  ): Store<T> =
    FileStore(
      DataStoreFactory.create(
        migrations = listOfNotNull(migration?.asDataMigration()),
        serializer = KotlinxDataStoreSerializer(defaultValue, json, serializer),
      ) {
        File(context.applicationContext.filesDir, "datastore/$fileName")
      },
    )

  fun int(fileName: String, defaultValue: Int): Store<Int> =
    create(Int.serializer(), defaultValue, fileName)

  fun boolean(fileName: String, defaultValue: Boolean): Store<Boolean> =
    create(Boolean.serializer(), defaultValue, fileName)
}

private class FileStore<T>(private val delegate: DataStore<T>) : Store<T> {
  override val data = delegate.data

  override suspend fun updateData(transform: suspend (T) -> T): T = delegate.updateData(transform)
}

private fun <T> StoreMigration<T>.asDataMigration(): DataMigration<T> =
  object : DataMigration<T> {
    override suspend fun shouldMigrate(currentData: T) = this@asDataMigration.shouldMigrate()

    override suspend fun migrate(currentData: T) = this@asDataMigration.migrate(currentData)

    override suspend fun cleanUp() = this@asDataMigration.cleanUp()
  }

fun <T> jsonFileStore(
  serializer: KSerializer<T>,
  defaultValue: T,
  json: Json,
  file: () -> File,
): Store<T> {
  val format =
    object : Serializer<T> {
      override val defaultValue = defaultValue

      override suspend fun readFrom(input: InputStream): T =
        try {
          json.decodeFromString(serializer, input.readBytes().decodeToString())
        } catch (e: SerializationException) {
          throw CorruptionException("Could not read JSON", e)
        }

      override suspend fun writeTo(t: T, output: OutputStream) {
        output.write(json.encodeToString(serializer, t).encodeToByteArray())
      }
    }
  return FileStore(DataStoreFactory.create(serializer = format, produceFile = file))
}
