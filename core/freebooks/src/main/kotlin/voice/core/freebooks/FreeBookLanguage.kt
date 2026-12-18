package voice.core.freebooks

import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.Locale
import kotlinx.serialization.Serializable
import voice.core.datastore.VoiceDataStoreFactory

// mirror: the codes of scripts/build_free_books_catalog.ts
@Serializable
enum class FreeBookLanguage(val code: String) {
  English("en"),
  German("de"),
  Spanish("es"),
  French("fr"),
  Dutch("nl"),
  Portuguese("pt"),
  Italian("it"),
  Greek("el"),
  Russian("ru"),
  Japanese("ja"),
  Polish("pl"),
  Chinese("zh"),
  Hebrew("he");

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
