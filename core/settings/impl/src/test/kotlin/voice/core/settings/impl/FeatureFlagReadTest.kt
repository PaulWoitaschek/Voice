package voice.core.settings.impl

import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import voice.core.datastore.jsonFileStore
import voice.core.featureflag.FeatureFlagFactory
import voice.core.remoteconfig.api.RemoteConfig
import voice.core.settings.FeatureFlagOverride
import voice.core.settings.FeatureFlagOverridesStore

class FeatureFlagReadTest {

  @Test(timeout = 10_000)
  fun `get does not wait for a read that resumes on the calling thread`() {
    val remoteConfig = mockk<RemoteConfig>()
    every { remoteConfig.string("flag", "") } returns "true"
    val readStarted = CompletableDeferred<Unit>()
    val file = createTempDirectory().resolve("overrides.json").toFile().apply { writeText("{}") }
    val overrides = serializer<Map<String, FeatureFlagOverride>>()
    val store =
      jsonFileStore(
        serializer = ReadSignallingSerializer(overrides, readStarted),
        defaultValue = emptyMap(),
        json = Json.Default,
      ) {
        file
      }

    Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { mainThread ->
      runBlocking(mainThread) {
        val flag =
          FeatureFlagFactory(
              remoteConfig,
              FeatureFlagOverridesStore(store.data, store::updateData),
              CoroutineScope(mainThread),
            )
            .boolean(key = "flag", description = "")
        readStarted.await()

        assertEquals(true, flag.get())
      }
    }
  }

  private class ReadSignallingSerializer<T>(
    private val delegate: KSerializer<T>,
    private val readStarted: CompletableDeferred<Unit>,
  ) : KSerializer<T> by delegate {
    override fun deserialize(decoder: Decoder): T {
      val _ = readStarted.complete(Unit)
      return delegate.deserialize(decoder)
    }
  }
}
