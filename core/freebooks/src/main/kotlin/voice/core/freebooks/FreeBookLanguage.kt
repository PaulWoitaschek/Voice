package voice.core.freebooks

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.util.Locale
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import voice.core.store.Store
import voice.core.store.StoreFactory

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
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class FreeBookLanguageStore(store: Store<FreeBookLanguage>) : Store<FreeBookLanguage> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = FreeBookLanguage.serializer(),
      defaultValue = FreeBookLanguage.of(Locale.getDefault()),
      fileName = "freeBookLanguage",
    ),
  )
}
