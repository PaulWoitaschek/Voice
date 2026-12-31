package voice.core.freebooks

import android.util.AtomicFile
import androidx.core.util.writeText
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import voice.core.logging.api.Logger

private const val CATALOG_URL = "https://voice.woitaschek.de/catalog/v1/series.json"
private const val MAX_BYTES = 1_048_576L

internal class SeriesCatalogCache(
  directory: File,
  private val clock: Clock,
  private val bundled: () -> InputStream,
) {
  private val file = AtomicFile(File(directory, "series-v1.json"))
  private var books: List<ListedSeries>? = null

  @Synchronized
  fun list(): List<ListedSeries>? {
    books?.let {
      return it
    }
    val local =
      read()?.json?.let(::parseUpdate)
        ?: try {
          bundled().bufferedReader().use { parseSeriesCatalog(it.readText()) }
        } catch (e: IOException) {
          Logger.w("Could not read the bundled catalog: ${e::class.simpleName}")
          null
        }
    books = local
    return local
  }

  fun refresh(client: OkHttpClient): Boolean {
    try {
      val attempt = beginCheck() ?: return false
      val request = Request.Builder().url(CATALOG_URL)
      attempt.etag
        ?.takeIf { tag -> tag.all { it in ' '..'~' } }
        ?.let { request.header("If-None-Match", it) }
      client.newCall(request.build()).execute().use { response ->
        if (response.code == 304) return false
        if (response.code != 200 || response.body.source().request(MAX_BYTES + 1)) {
          Logger.w("Rejected catalog response with HTTP ${response.code}")
          return false
        }
        val json = response.body.string()
        val updated = parseUpdate(json)
        if (updated == null) {
          Logger.w("Rejected an invalid catalog")
          return false
        }
        synchronized(this) {
          save(attempt.copy(etag = response.header("ETag"), json = json))
          books = updated
        }
        return true
      }
    } catch (e: IOException) {
      Logger.d("Could not update the catalog: ${e::class.simpleName}")
      return false
    }
  }

  @Synchronized
  private fun beginCheck(): Snapshot? {
    val now = clock.now().toEpochMilliseconds()
    val previous = read()
    if (previous != null && (now - previous.checkedAt).milliseconds < 1.days) {
      if (now < previous.checkedAt) save(previous.copy(checkedAt = now))
      return null
    }
    // order: count failed and concurrent visits before sending the request
    val valid = previous?.takeIf { it.json?.let(::parseUpdate) != null }
    val attempt = Snapshot(now, valid?.etag, valid?.json)
    save(attempt)
    return attempt
  }

  private fun parseUpdate(json: String): List<ListedSeries>? =
    parseSeriesCatalog(json)?.takeIf { series ->
      FreeBookLanguage.entries.all { language -> series.any { it.language == language.code } }
    }

  private fun read(): Snapshot? =
    try {
      Json.decodeFromString<Snapshot>(file.readFully().decodeToString())
    } catch (_: IOException) {
      null
    } catch (_: SerializationException) {
      null
    }

  private fun save(snapshot: Snapshot) {
    file.writeText(Json.encodeToString(snapshot))
  }

  @Serializable
  private data class Snapshot(val checkedAt: Long, val etag: String?, val json: String?)
}
