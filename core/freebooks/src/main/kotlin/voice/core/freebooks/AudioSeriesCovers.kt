package voice.core.freebooks

import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.request.Options
import coil3.toUri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import java.io.IOException
import kotlinx.coroutines.flow.first
import voice.core.data.BookId
import voice.core.data.audioSeriesIdentifier
import voice.core.settings.AudioSeriesStore

// mirror: [voice.core.data.Book.serverCoverUrl] gives the id of a series as its cover
@ContributesIntoSet(AppScope::class, binding = binding<Fetcher.Factory<Uri>>())
@Inject
class AudioSeriesCovers(
  private val catalog: AudioSeriesCatalog,
  private val store: AudioSeriesStore,
) : Fetcher.Factory<Uri> {

  override fun create(
    data: Uri,
    options: Options,
    imageLoader: ImageLoader,
  ): Fetcher? {
    val identifier = BookId(data.toString()).audioSeriesIdentifier ?: return null
    // perf: the address of the cover isn't part of the key, so the cache stays when it changes
    val cacheOptions = options.copy(diskCacheKey = options.diskCacheKey ?: data.toString())
    return Fetcher {
      val url = coverUrl(identifier) ?: throw IOException("The series has no cover")
      imageLoader.components.newFetcher(url.toUri(), cacheOptions, imageLoader)?.first?.fetch()
    }
  }

  internal suspend fun coverUrl(identifier: String): String? =
    catalog.find(identifier)?.coverUrl ?: store.data.first()[identifier]?.coverUrl
}
