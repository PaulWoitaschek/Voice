package voice.core.audiobookshelf.http

import java.lang.reflect.Type
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.serializer
import okhttp3.ResponseBody
import retrofit2.Converter
import retrofit2.Retrofit

// perf: Retrofit's converter reads a response into one string first, and the books of a large
// library don't fit into memory that way
internal class StreamingJsonConverterFactory(private val json: Json) : Converter.Factory() {

  @OptIn(ExperimentalSerializationApi::class)
  override fun responseBodyConverter(
    type: Type,
    annotations: Array<out Annotation>,
    retrofit: Retrofit,
  ): Converter<ResponseBody, *> {
    val deserializer = json.serializersModule.serializer(type)
    return Converter { body -> body.use { json.decodeFromStream(deserializer, it.byteStream()) } }
  }
}
