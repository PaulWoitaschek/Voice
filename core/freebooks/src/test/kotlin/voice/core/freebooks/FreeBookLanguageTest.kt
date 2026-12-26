package voice.core.freebooks

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import voice.core.settings.Setting

class FreeBookLanguageTest {

  @Test
  fun `a phone in German starts with German`() {
    assertEquals(FreeBookLanguage.German, FreeBookLanguage.of(Locale.GERMANY))
  }

  @Test
  fun `a phone in Austrian German starts with German`() {
    assertEquals(FreeBookLanguage.German, FreeBookLanguage.of(Locale.forLanguageTag("de-AT")))
  }

  @Test
  fun `a phone in a language without audio series starts with English`() {
    assertEquals(FreeBookLanguage.English, FreeBookLanguage.of(Locale.forLanguageTag("sv-SE")))
  }

  @Test
  fun `only languages with audio series are available`() {
    assertEquals(
      listOf("en", "de"),
      FreeBookLanguage.entries.map { it.code },
    )
  }

  @Test
  fun `a saved language without series still opens the English shelf`() {
    assertEquals(FreeBookLanguage.English, Json.decodeFromString<FreeBookLanguage>("\"Spanish\""))
  }

  @Test
  fun `the chosen language stays`() = runTest {
    val store = FreeBookLanguageStore(Setting(FreeBookLanguage.German))

    store.updateData { FreeBookLanguage.English }

    assertEquals(FreeBookLanguage.English, store.data.first())
  }
}
