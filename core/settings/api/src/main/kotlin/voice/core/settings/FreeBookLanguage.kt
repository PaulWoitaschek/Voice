package voice.core.settings

import java.util.Locale
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

@OptIn(ExperimentalSerializationApi::class)
@Serializable
enum class FreeBookLanguage(val code: String) {
  // compat: the shelf used to offer more languages, with English series for all of them
  @JsonNames(
    "Spanish",
    "French",
    "Dutch",
    "Portuguese",
    "Italian",
    "Greek",
    "Russian",
    "Japanese",
    "Polish",
    "Chinese",
    "Hebrew",
  )
  English("en"),
  German("de");

  companion object {
    fun of(locale: Locale): FreeBookLanguage =
      entries.find { it.code == locale.language } ?: English
  }
}
