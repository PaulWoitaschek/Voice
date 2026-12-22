package voice.core.audiobookshelf.download

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.trackRef
import voice.core.data.RSS_SCHEME
import voice.core.playback.RssEpisodeUrls
import voice.core.playback.di.RemoteMediaDataSource

@SingleIn(AppScope::class)
@Inject
internal class AudiobookshelfMedia(
  context: Context,
  private val http: AudiobookshelfHttp,
  private val accountStore: AccountStore,
  private val preferencesStore: PreferencesStore,
  private val sdCard: SdCard,
  private val rss: RssEpisodeUrls,
) {

  val databaseProvider = StandaloneDatabaseProvider(context)
  private val rssClient = http.client.newBuilder().followSslRedirects(false).build()

  // perf: no backup: downloads are large and come back from the server
  private val phoneFolder = File(context.noBackupFilesDir, "audiobookshelf/downloads")

  // guard: only one cache may own a folder, so each stays open once it is opened
  private val caches = HashMap<File, SimpleCache>()

  // guard: a cache that reads files which are gone drops them from its index, so the downloads
  // would not come back with the SD card
  fun cache(): SimpleCache? {
    val folder =
      when (runBlocking { preferencesStore.data.first() }.downloadStorage) {
        DownloadStorage.Phone -> phoneFolder
        DownloadStorage.SdCard -> sdCard.folder()
      } ?: return null
    return synchronized(caches) {
      caches.getOrPut(folder) { SimpleCache(folder, NoOpCacheEvictor(), databaseProvider) }
    }
  }

  /**
   * product: Plays what was downloaded and streams the rest. Streaming doesn't write to the cache,
   * which only holds what the listener chose to download.
   */
  val playbackDataSourceFactory: DataSource.Factory = DataSource.Factory {
    dataSource(currentAccount(), cache())
  }

  private fun currentAccount(): Account? = runBlocking { accountStore.data.first() }

  private fun dataSource(account: Account?, cache: SimpleCache?): DataSource {
    var client = http.client
    val upstream = OkHttpDataSource.Factory { request -> client.newCall(request) }
    val source =
      if (cache == null) upstream.createDataSource()
      else
        CacheDataSource.Factory()
          .setCache(cache)
          .setUpstreamDataSourceFactory(upstream)
          .setCacheWriteDataSinkFactory(null)
          .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
          .createDataSource()

    // guard: the SD card can still hold audio if it was missing during sign-out
    return ResolvingDataSource(source) { spec ->
      val uri = spec.uri.toString()
      if (spec.uri.scheme == RSS_SCHEME) {
        client = rssClient
        val url = runBlocking { rss.episodeUrl(uri) } ?: throw IOException("Missing episode")
        return@ResolvingDataSource spec.buildUpon().setUri(url).setKey(uri).build()
      }
      if (!isServerFile(uri)) {
        client = http.client
        return@ResolvingDataSource spec
      }
      val track =
        account?.trackRef(uri) ?: throw IOException("The track belongs to another account")
      if (!account.sameLogin(currentAccount())) throw IOException("The login changed")
      client = http.authenticatedClient(account)
      spec
        .buildUpon()
        .setUri("${account.serverUrl}api/items/${track.itemId}/file/${track.ino}")
        .setKey(uri)
        .build()
    }
  }

  fun downloader(
    request: DownloadRequest,
    executor: Executor,
  ): Downloader {
    val cache = cache() ?: return MissingStorageDownloader
    val account = currentAccount()
    return ProgressiveDownloader(
      MediaItem.Builder().setUri(request.uri).setCustomCacheKey(request.customCacheKey).build(),
      CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory {
        dataSource(account, cache = null)
      },
      executor,
    )
  }

  // guard: removals while the SD card is missing leave their files on it
  fun clearCache() {
    val cache = cache() ?: return
    cache.keys.forEach(cache::removeResource)
  }
}

private object MissingStorageDownloader : Downloader {
  override fun download(progressListener: Downloader.ProgressListener?) {
    throw IOException("The SD card is missing")
  }

  override fun cancel() {}

  override fun remove() {}
}

@BindingContainer
@ContributesTo(AppScope::class)
object AudiobookshelfMediaModule {

  @Provides
  @RemoteMediaDataSource
  private fun remoteMediaDataSourceFactory(media: AudiobookshelfMedia): DataSource.Factory =
    media.playbackDataSourceFactory
}
