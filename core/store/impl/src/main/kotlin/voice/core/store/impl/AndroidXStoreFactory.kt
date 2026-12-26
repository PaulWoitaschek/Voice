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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import voice.core.logging.api.Logger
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
    useDefaultOnReadFailure: Boolean,
  ): Store<T> =
    AndroidXStore(
      DataStoreFactory.create(
        migrations = migrations.map(::Migration),
        serializer = JsonStreamSerializer(defaultValue, json, serializer),
      ) {
        File(context.applicationContext.filesDir, "datastore/$fileName")
      },
      defaultValue,
      useDefaultOnReadFailure,
    )

  override fun <T> createJson(
    serializer: KSerializer<T>,
    defaultValue: T,
    json: Json,
    file: () -> File,
  ): Store<T> {
    val format = JsonTextSerializer(defaultValue, json, serializer)
    return AndroidXStore(
      DataStoreFactory.create(serializer = format, produceFile = file),
      defaultValue,
      useDefaultOnReadFailure = false,
    )
  }
}

private class AndroidXStore<T>(
  private val delegate: DataStore<T>,
  private val defaultValue: T,
  private val useDefaultOnReadFailure: Boolean,
) : Store<T> {
  private data class Loaded<T>(val value: T)

  private val current = MutableStateFlow<Loaded<T>?>(null)
  private val writes = Mutex()

  override val data: Flow<T> =
    current
      .onStart {
        try {
          load()
        } catch (e: IOException) {
          if (!useDefaultOnReadFailure) throw e
          Logger.w(e, "Could not read store")
        } catch (e: SerializationException) {
          if (!useDefaultOnReadFailure) throw e
          Logger.w(e, "Could not decode store")
        }
      }
      .map { if (it == null) defaultValue else it.value }

  override val value: T
    get() {
      current.value?.let {
        return it.value
      }
      return runBlocking(Dispatchers.IO) { data.first() }
    }

  private suspend fun load() {
    if (current.value == null) {
      // order: DataStore must release its initialization lock even when Main blocks in value.
      val saved = withContext(Dispatchers.IO) { delegate.data.first() }
      current.compareAndSet(null, Loaded(saved))
    }
  }

  override suspend fun updateData(transform: suspend (T) -> T): T {
    return writes.withLock {
      load()
      val caller = currentCoroutineContext()
      // order: DataStore can commit after cancellation. Publish the result before checking the
      // caller.
      try {
        withContext(NonCancellable) {
          delegate
            .updateData { withContext(caller) { transform(it) } }
            .also {
              current.value = Loaded(it)
            }
        }
      } finally {
        caller.ensureActive()
      }
    }
  }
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
