package voice.core.settings.impl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.datastore.StoreFactory
import voice.core.settings.Assignment
import voice.core.settings.FeatureFlagOverride
import voice.core.settings.StoredAudioSeries

@RunWith(AndroidJUnit4::class)
class CacheStoresModuleTest {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val factory = StoreFactory(Json.Default, application)

  @Test
  fun `a saved experiment keeps its group`() = runTest {
    application.saved("experiments", """{"first":"Control"}""")
    val experiments = CacheStoresModule.experiments(factory)

    experiments.assignIfUnset("first", Assignment.Test)
    experiments.assignIfUnset("second", Assignment.Test)

    assertEquals(
      mapOf("first" to Assignment.Control, "second" to Assignment.Test),
      experiments.data.first(),
    )
  }

  @Test
  fun `overrides keep the type names written before the settings move`() = runTest {
    val stored =
      """{"flag":{"type":"voice.core.featureflag.FeatureFlagOverride.BooleanValue","value":true},""" +
        """"style":{"type":"voice.core.featureflag.FeatureFlagOverride.StringValue","value":"Calm"},""" +
        """"seconds":{"type":"voice.core.featureflag.FeatureFlagOverride.LongValue","value":30}}"""
    val file = application.saved("featureFlagOverrides", stored)
    val overrides = CacheStoresModule.featureFlagOverrides(factory)

    assertEquals(
      mapOf(
        "flag" to FeatureFlagOverride.BooleanValue(true),
        "style" to FeatureFlagOverride.StringValue("Calm"),
        "seconds" to FeatureFlagOverride.LongValue(30),
      ),
      overrides.data.first(),
    )
    val _ = overrides.put("other", FeatureFlagOverride.BooleanValue(false))
    val _ = overrides.remove("other")
    assertEquals(stored, file.readText())
  }

  @Test
  fun `removing old covers keeps the colors of new and existing covers`() = runTest {
    application.saved("coverSeedColors", """{"old":-1,"existing":-2}""")
    val colors = CacheStoresModule.coverSeedColors(factory)

    colors.put("new", -3)
    colors.retain { it != "old" }

    assertEquals(mapOf("existing" to -2, "new" to -3), colors.data.first())
  }

  @Test
  fun `a late feed cannot change the episode IDs of a newer series`() = runTest {
    application.saved(
      "audioSeries",
      """{"series":{"feedUrl":"feed","coverUrl":"cover","feedReadAt":1}}""",
    )
    val series = CacheStoresModule.audioSeries(factory)
    val old = series.data.first().getValue("series")
    assertEquals(StoredAudioSeries("feed", "cover", 1), old)
    val newer = old.copy(feedReadAt = 2)

    series.put("series", newer)
    series.updateGuidsIfUnchanged("series", old, mapOf("url" to "guid"))

    assertEquals(newer, series.data.first()["series"])
  }
}
