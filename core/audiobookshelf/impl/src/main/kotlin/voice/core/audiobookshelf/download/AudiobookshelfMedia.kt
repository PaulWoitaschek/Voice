package voice.core.audiobookshelf.download

import android.content.Context
import androidx.core.net.toUri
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
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.trackRef
import voice.core.playback.di.RemoteMediaDataSource

/**
 * compat: The audio of streamed books. The chapters of server books point to `abs://` ids, which
 * only turn into urls on the server when the audio is fetched. Downloads live in a cache keyed by
 * those ids, so a downloaded book plays from the device no matter where the server is. The chapters
 * of free books are urls, which pass through as they are.
 */
@SingleIn(AppScope::class)
@Inject
internal class AudiobookshelfMedia(
  context: Context,
  http: AudiobookshelfHttp,
  private val accountStore: AccountStore,
  private val preferencesStore: PreferencesStore,
  private val sdCard: SdCard,
) {

  val databaseProvider = StandaloneDatabaseProvider(context)

  // perf: no backup: downloads are large and come back from the server
  private val phoneFolder = File(context.noBackupFilesDir, "audiobookshelf/downloads")

  // guard: only one cache may own a folder, so each stays open once it is opened
  private val caches = HashMap<File, SimpleCache>()

  private val upstream: DataSource.Factory =
    ResolvingDataSource.Factory(
      OkHttpDataSource.Factory(http.authenticatedClient),
    ) { dataSpec ->
      val track = trackRef(dataSpec.uri.toString()) ?: return@Factory dataSpec
      val account =
        runBlocking { accountStore.data.first() }
          ?: throw IOException("Not signed in to Audiobookshelf")
      dataSpec.withUri("${account.serverUrl}api/items/${track.itemId}/file/${track.ino}".toUri())
    }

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
    val cache = cache() ?: return@Factory upstream.createDataSource()
    CacheDataSource.Factory()
      .setCache(cache)
      .setUpstreamDataSourceFactory(upstream)
      .setCacheWriteDataSinkFactory(null)
      .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
      .createDataSource()
  }

  fun downloader(
    request: DownloadRequest,
    executor: Executor,
  ): Downloader {
    val cache = cache() ?: return MissingStorageDownloader
    return ProgressiveDownloader(
      MediaItem.Builder().setUri(request.uri).setCustomCacheKey(request.customCacheKey).build(),
      CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream),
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
