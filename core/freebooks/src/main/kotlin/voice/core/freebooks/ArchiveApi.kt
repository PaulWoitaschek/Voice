package voice.core.freebooks

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonTransformingSerializer
import retrofit2.http.GET
import retrofit2.http.Path

internal interface ArchiveApi {

  @GET("metadata/{identifier}")
  suspend fun metadata(@Path("identifier") identifier: String): MetadataResponse
}

@Serializable
internal data class MetadataResponse(
  val metadata: ItemMetadata? = null,
  val files: List<ItemFile> = emptyList(),
)

@Serializable
internal data class ItemMetadata(
  val identifier: String,
  @Serializable(with = TextListSerializer::class) val title: List<String> = emptyList(),
  @Serializable(with = TextListSerializer::class) val creator: List<String> = emptyList(),
  @Serializable(with = TextListSerializer::class) val description: List<String> = emptyList(),
)

@Serializable
internal data class ItemFile(
  val name: String,
  val format: String? = null,
  val title: String? = null,
  val length: String? = null,
  val size: String? = null,
)

// format: a field with one value is plain text, with more values it is a list
internal object TextListSerializer :
  JsonTransformingSerializer<List<String>>(ListSerializer(String.serializer())) {

  override fun transformDeserialize(element: JsonElement): JsonElement =
    element as? JsonArray ?: JsonArray(listOf(element))
}
