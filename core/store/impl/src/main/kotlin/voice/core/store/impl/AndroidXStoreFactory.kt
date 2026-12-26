package voice.core.store.impl

import android.app.Application
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import voice.core.store.Store
import voice.core.store.StoreFactory
import voice.core.store.StoreMigration

@Inject
@ContributesBinding(AppScope::class)
class AndroidXStoreFactory(
  private val json: Json,
  private val context: Application,
) : StoreFactory {
  override fun <T> create(
    serializer: KSerializer<T>,
    defaultValue: T,
    fileName: String,
    migrations: List<StoreMigration<T>>,
  ): Store<T> =
    AndroidXStore(
      DataStoreFactory.create(
        migrations = migrations.map(::Migration),
        serializer = JsonStreamSerializer(defaultValue, json, serializer),
      ) {
        File(context.applicationContext.filesDir, "datastore/$fileName")
      },
    )

  override fun <T> createJson(
    serializer: KSerializer<T>,
    defaultValue: T,
    json: Json,
    file: () -> File,
  ): Store<T> {
    val format = JsonTextSerializer(defaultValue, json, serializer)
    return AndroidXStore(DataStoreFactory.create(serializer = format, produceFile = file))
  }
}

private class AndroidXStore<T>(private val delegate: DataStore<T>) : Store<T> {
  override val data = delegate.data

  override suspend fun updateData(transform: suspend (T) -> T): T = delegate.updateData(transform)
}

private class Migration<T>(private val migration: StoreMigration<T>) : DataMigration<T> {
  override suspend fun shouldMigrate(currentData: T) = migration.shouldMigrate(currentData)

  override suspend fun migrate(currentData: T) = migration.migrate(currentData)

  override suspend fun cleanUp() = migration.cleanUp()
}

private class JsonStreamSerializer<T>(
  override val defaultValue: T,
  private val json: Json,
  private val serializer: KSerializer<T>,
) : Serializer<T> {

  @OptIn(ExperimentalSerializationApi::class)
  override suspend fun readFrom(input: InputStream): T = json.decodeFromStream(serializer, input)

  @OptIn(ExperimentalSerializationApi::class)
  override suspend fun writeTo(
    t: T,
    output: OutputStream,
  ) {
    json.encodeToStream(serializer, t, output)
  }
}

private class JsonTextSerializer<T>(
  override val defaultValue: T,
  private val json: Json,
  private val serializer: KSerializer<T>,
) : Serializer<T> {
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
