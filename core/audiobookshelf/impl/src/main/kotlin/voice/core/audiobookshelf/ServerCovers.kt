package voice.core.audiobookshelf

import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.toUri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import java.io.IOException
import kotlinx.coroutines.flow.first
import voice.core.audiobookshelf.account.AccountStore
import voice.core.data.AUDIOBOOKSHELF_SCHEME
import voice.core.data.BookId

@ContributesIntoSet(AppScope::class, binding = binding<Fetcher.Factory<Uri>>())
@Inject
public class ServerCovers internal constructor(private val accountStore: AccountStore) :
  Fetcher.Factory<Uri> {

  override fun create(
    data: Uri,
    options: Options,
    imageLoader: ImageLoader,
  ): Fetcher? {
    if (data.scheme != AUDIOBOOKSHELF_SCHEME || data.authority != "item") return null
    val bookId = BookId(data.toString().substringBeforeLast("/cover"))
    val cacheOptions = options.copy(diskCacheKey = options.diskCacheKey ?: data.toString())
    return Fetcher {
      val account = accountStore.data.first() ?: throw IOException("Signed out")
      val itemId =
        account.itemId(bookId) ?: throw IOException("The cover belongs to another account")
      val url = "${account.serverUrl}api/items/$itemId/cover?width=800&format=jpeg".toUri()
      val result = imageLoader.components.newFetcher(url, cacheOptions, imageLoader)?.first?.fetch()
      // guard: a captive portal answers with a page, which must not stay in the cache as the cover
      if (result is SourceFetchResult && result.mimeType?.startsWith("image/") != true) {
        result.source.close()
        imageLoader.diskCache?.remove(cacheOptions.diskCacheKey!!)
        throw IOException("The server sent no image")
      }
      if (!account.sameLogin(accountStore.data.first())) {
        if (result is SourceFetchResult) {
          result.source.close()
          if (result.dataSource == DataSource.NETWORK) {
            imageLoader.diskCache?.remove(cacheOptions.diskCacheKey!!)
          }
        }
        throw IOException("The login changed")
      }
      result
    }
  }
}
