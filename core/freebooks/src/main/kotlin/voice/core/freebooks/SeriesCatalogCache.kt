package voice.core.freebooks

import android.util.AtomicFile
import androidx.core.util.writeText
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.time.Clock
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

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
      read()?.json?.let(::parseSeriesCatalog)
        ?: try {
          bundled().bufferedReader().use { parseSeriesCatalog(it.readText()) }
        } catch (_: IOException) {
          null
        }
    books = local
    return local
  }

  fun refresh(client: OkHttpClient): Boolean {
    try {
      val attempt = beginCheck() ?: return false
      val request = Request.Builder().url(CATALOG_URL)
      attempt.etag?.let { request.header("If-None-Match", it) }
      client.newCall(request.build()).execute().use { response ->
        if (response.code != 200 || response.body.source().request(MAX_BYTES + 1)) return false
        val json = response.body.string()
        val updated = parseSeriesCatalog(json) ?: return false
        if (
          !FreeBookLanguage.entries.all { language -> updated.any { it.language == language.code } }
        )
          return false
        synchronized(this) {
          save(attempt.copy(etag = response.header("ETag"), json = json))
          books = updated
        }
        return true
      }
    } catch (_: IOException) {
      return false
    }
  }

  @Synchronized
  private fun beginCheck(): Snapshot? {
    val now = clock.now().toEpochMilliseconds()
    val previous = read()
    if (previous != null && (now - previous.checkedAt).milliseconds in ZERO..<1.days) return null
    // order: count failed and concurrent visits before sending the request
    val attempt = Snapshot(now, previous?.etag, previous?.json)
    save(attempt)
    return attempt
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
