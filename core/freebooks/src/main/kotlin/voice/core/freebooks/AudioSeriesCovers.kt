package voice.core.freebooks

import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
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
import voice.core.data.rssFeedId

// mirror: [voice.core.data.Book.serverCoverUrl] gives the id of a series as its cover
@ContributesIntoSet(AppScope::class, binding = binding<Fetcher.Factory<Uri>>())
@Inject
class AudioSeriesCovers(
  private val catalog: AudioSeriesCatalog,
  private val store: AudioSeriesStore,
) : Fetcher.Factory<Uri> {

  private val rss = OkHttpNetworkFetcherFactory(callFactory = { catalog.client })

  override fun create(
    data: Uri,
    options: Options,
    imageLoader: ImageLoader,
  ): Fetcher? {
    val model = data.toString()
    if (model.startsWith("rss+https://")) {
      return rss.create(model.removePrefix("rss+").toUri(), options, imageLoader)
    }
    val id = BookId(model)
    val identifier = id.audioSeriesIdentifier ?: return null
    val feed = id.rssFeedId
    // perf: the address of the cover isn't part of the key, so the cache stays when it changes
    val cacheOptions = options.copy(diskCacheKey = options.diskCacheKey ?: model)
    return Fetcher {
      val url = coverUrl(identifier, feed) ?: throw IOException("The series has no cover")
      if (feed != null) rss.create(url.toUri(), cacheOptions, imageLoader)?.fetch()
      else imageLoader.components.newFetcher(url.toUri(), cacheOptions, imageLoader)?.first?.fetch()
    }
  }

  private suspend fun coverUrl(identifier: String, feed: String?): String? {
    if (feed != null) return store.data.first()["rss/$feed"]?.coverUrl?.ifBlank { null }
    return catalog.find(identifier)?.coverUrl ?: store.data.first()[identifier]?.coverUrl
  }
}
