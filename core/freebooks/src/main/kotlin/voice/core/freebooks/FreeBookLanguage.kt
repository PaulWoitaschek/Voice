package voice.core.freebooks

import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.Locale
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import voice.core.datastore.VoiceDataStoreFactory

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

@SingleIn(AppScope::class)
class FreeBookLanguageStore(store: DataStore<FreeBookLanguage>) :
  DataStore<FreeBookLanguage> by store {

  @Inject
  constructor(
    factory: VoiceDataStoreFactory,
  ) : this(
    factory.create(
      serializer = FreeBookLanguage.serializer(),
      defaultValue = FreeBookLanguage.of(Locale.getDefault()),
      fileName = "freeBookLanguage",
    ),
  )
}
