package voice.core.featureflag

import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.remoteconfig.api.RemoteConfig
import voice.core.settings.FeatureFlagOverride
import voice.core.settings.FeatureFlagOverridesStore

class FeatureFlagFactoryTest {

  private enum class Style {
    Classic,
    Calm,
  }

  private val remoteConfig = mockk<RemoteConfig>()
  private val memory = MemoryStore(emptyMap<String, FeatureFlagOverride>())
  private val overridesStore = FeatureFlagOverridesStore(memory.data, memory::updateData)

  private fun TestScope.styleFlag(remoteValue: String): FeatureFlag<Style> {
    every { remoteConfig.string("style", "") } returns remoteValue
    return FeatureFlagFactory(remoteConfig, overridesStore, backgroundScope)
      .enum(key = "style", description = "", defaultValue = Style.Classic, entries = Style.entries)
  }

  private fun TestScope.booleanFlag(remoteValue: String): FeatureFlag<Boolean> {
    every { remoteConfig.string("flag", "") } returns remoteValue
    return FeatureFlagFactory(remoteConfig, overridesStore, backgroundScope)
      .boolean(key = "flag", description = "")
  }

  @Test
  fun `enum flag reads the remote config entry by name`() = runTest {
    assertEquals(Style.Calm, styleFlag(remoteValue = "Calm").get())
  }

  @Test
  fun `enum flag falls back to the default for an unknown remote value`() = runTest {
    assertEquals(Style.Classic, styleFlag(remoteValue = "Unknown").get())
  }

  @Test
  fun `a flag with an empty remote value has the default as its source`() = runTest {
    assertEquals(
      FeatureFlagValue(Style.Classic, FlagSource.Default),
      styleFlag(remoteValue = "").flow.first(),
    )
  }

  @Test
  fun `a boolean flag reads true and false from the remote config`() = runTest {
    assertEquals(FeatureFlagValue(true, FlagSource.Remote), booleanFlag("true").flow.first())
    assertEquals(FeatureFlagValue(false, FlagSource.Remote), booleanFlag("false").flow.first())
  }

  @Test
  fun `a boolean flag with a remote value that is no boolean has the default as its source`() =
    runTest {
      assertEquals(
        FeatureFlagValue(false, FlagSource.Default),
        booleanFlag("FindBooks").flow.first(),
      )
    }

  @Test
  fun `an enum flag with an unknown remote value has the default as its source`() = runTest {
    assertEquals(
      FeatureFlagValue(Style.Classic, FlagSource.Default),
      styleFlag(remoteValue = "Unknown").flow.first(),
    )
  }

  @Test
  fun `enum flag override wins over the remote config`() = runTest {
    val flag = styleFlag(remoteValue = "Classic")

    flag.overwrite(Style.Calm)
    runCurrent()

    assertEquals(Style.Calm, flag.get())
    assertEquals(FeatureFlagValue(Style.Calm, FlagSource.Override), flag.flow.first())
  }

  @Test
  fun `enum flag ignores an override of an entry that no longer exists`() = runTest {
    val _ = overridesStore.put("style", FeatureFlagOverride.StringValue("Removed"))

    val flag = styleFlag(remoteValue = "Calm")

    assertEquals(FeatureFlagValue(Style.Calm, FlagSource.Remote), flag.flow.first())
  }

  @Test
  fun `long flag reads the remote config and an override wins`() = runTest {
    every { remoteConfig.string("seconds", "") } returns "60"
    val flag =
      FeatureFlagFactory(remoteConfig, overridesStore, backgroundScope)
        .long(key = "seconds", description = "", defaultValue = 30)
    assertEquals(60, flag.get())

    flag.overwrite(90)
    runCurrent()

    assertEquals(FeatureFlagValue(90L, FlagSource.Override), flag.flow.first())
  }

  @Test
  fun `clearing an override restores the remote value and keeps the other overrides`() = runTest {
    val _ = overridesStore.put("other", FeatureFlagOverride.LongValue(30))
    val flag = booleanFlag(remoteValue = "true")
    flag.overwrite(false)
    runCurrent()
    assertEquals(false, flag.get())

    flag.clearOverwrite()
    runCurrent()

    assertEquals(true, flag.get())
    assertEquals(FeatureFlagValue(true, FlagSource.Remote), flag.flow.first())
    assertEquals(mapOf("other" to FeatureFlagOverride.LongValue(30)), overridesStore.data.first())
  }
}
