package voice.core.freebooks

import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.Locale
import kotlinx.serialization.Serializable
import voice.core.datastore.VoiceDataStoreFactory

// format: the catalog names a language by its English name or by one of its ISO 639 codes, so a
// search asks for all of them
@Serializable
enum class FreeBookLanguage(
  val code: String,
  internal val aliases: List<String>,
) {
  English("en", listOf("English", "eng")),
  German("de", listOf("German", "ger", "deu")),
  Spanish("es", listOf("Spanish", "spa")),
  French("fr", listOf("French", "fre", "fra")),
  Dutch("nl", listOf("Dutch", "dut", "nld")),
  Portuguese("pt", listOf("Portuguese", "por")),
  Italian("it", listOf("Italian", "ita")),
  Greek("el", listOf("Greek", "gre", "ell", "grc")),
  Russian("ru", listOf("Russian", "rus")),
  Japanese("ja", listOf("Japanese", "jpn")),
  Polish("pl", listOf("Polish", "pol")),
  Chinese("zh", listOf("Chinese", "chi", "zho")),
  Hebrew("he", listOf("Hebrew", "heb"));

  companion object {

    fun of(locale: Locale): FreeBookLanguage =
      // platform: Java reads some codes as their old form, like "iw" for Hebrew, so both sides go
      // through it
      entries.find { Locale.forLanguageTag(it.code).language == locale.language } ?: English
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
