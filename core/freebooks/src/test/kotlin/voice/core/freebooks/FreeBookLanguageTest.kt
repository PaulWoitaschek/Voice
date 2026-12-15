package voice.core.freebooks

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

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
  fun `a phone in Hebrew starts with Hebrew`() {
    assertEquals(FreeBookLanguage.Hebrew, FreeBookLanguage.of(Locale.forLanguageTag("he-IL")))
  }

  @Test
  fun `a phone in a language without enough books starts with English`() {
    assertEquals(FreeBookLanguage.English, FreeBookLanguage.of(Locale.forLanguageTag("sv-SE")))
  }

  @Test
  fun `the languages are in the order of their number of books`() {
    assertEquals(
      listOf("en", "de", "es", "fr", "nl", "pt", "it", "el", "ru", "ja", "pl", "zh", "he"),
      FreeBookLanguage.entries.map { it.code },
    )
  }

  @Test
  fun `the chosen language stays`() = runTest {
    val store = FreeBookLanguageStore(MemoryDataStore(FreeBookLanguage.German))

    store.updateData { FreeBookLanguage.French }

    assertEquals(FreeBookLanguage.French, store.data.first())
  }
}
