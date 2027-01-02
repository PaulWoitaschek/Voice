package voice.core.audiobookshelf.download

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import voice.core.audiobookshelf.MemoryBookRepository
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.Preferences
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.chapterId
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.serverBook
import voice.core.audiobookshelf.streamedBook
import voice.core.audiobookshelf.testAccount
import voice.core.data.Book
import voice.core.store.Store

@RunWith(AndroidJUnit4::class)
class SdCardDownloadsTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val server = MockWebServer()
  private val cardFolder = File(createTempDirectory().toFile(), "audiobookshelf/downloads")
  private val phoneFolder = File(context.noBackupFilesDir, "audiobookshelf/downloads")
  private val cardPresent = MutableStateFlow(true)
  private val sdCard =
    mockk<SdCard> {
      every { folder() } answers { cardFolder.takeIf { cardPresent.value } }
      every { present } returns cardPresent
    }
  private val preferences = Store(Preferences())
  private lateinit var account: Account
  private lateinit var books: List<Book>
  private lateinit var accountStore: AccountStore
  private lateinit var media: AudiobookshelfMedia
  private lateinit var downloads: AudiobookshelfDownloads

  @Before
  fun setUp() {
    server.start()
    account = testAccount.copy(serverUrl = server.url("/").toString())
    accountStore = AccountStore(Store(account))
    books = List(3) { serverBook("item$it", account) }
    val preferencesStore = PreferencesStore(preferences)
    media =
      AudiobookshelfMedia(
        context = context,
        http = AudiobookshelfHttp(accountStore, OkHttpClient()),
        accountStore = accountStore,
        preferencesStore = preferencesStore,
        sdCard = sdCard,
        rss = { server.url("/personal/episode.mp3?token=one").toString() },
      )
    downloads =
      AudiobookshelfDownloads(
        context = context,
        media = media,
        bookRepository = MemoryBookRepository(*books.toTypedArray()),
        preferencesStore = preferencesStore,
        notifications = mockk(relaxed = true),
        sdCard = sdCard,
      )
  }

  @After
  fun tearDown() {
    server.close()
    cardFolder.parentFile!!.parentFile!!.deleteRecursively()
    phoneFolder.deleteRecursively()
  }

  @Test
  fun `with the SD card chosen a downloaded book lies on the SD card`() {
    chooseSdCard()

    downloaded(books[0])

    assertEquals("Bearer ${account.accessToken}", server.takeRequest().headers["Authorization"])
    assertTrue(cardFolder.walk().any { it.name.endsWith(".exo") })
    assertFalse(phoneFolder.walk().any { it.name.endsWith(".exo") })
  }

  @Test
  fun `downloads on the SD card play offline`() {
    chooseSdCard()
    downloaded(books[0])
    server.close()

    assertContentEquals(AUDIO, play(books[0]))
  }

  @Test
  fun `with the SD card chosen and pulled a downloaded book offline is not available offline`() {
    chooseSdCard()
    downloaded(books[0])
    server.close()
    cardPresent.value = false
    start()

    assertNull(await { downloads.states.first() }[books[0].id])
    assertFailsWith<IOException> { play(books[0]) }
  }

  @Test
  fun `with the SD card chosen and pulled a new download fails`() {
    chooseSdCard()
    cardPresent.value = false
    start()

    await { downloads.download(books[0].id) }

    assertEquals(
      BookDownloadState.Failed,
      await { downloads.states.first { it.isNotEmpty() } }[books[0].id],
    )
    assertTrue(downloads.downloadManager.currentDownloads.isEmpty())
  }

  @Test
  fun `a download to the SD card waits while the card is missing and goes on when it is back`() {
    chooseSdCard()
    index(books[0], Download.STATE_QUEUED)
    cardPresent.value = false
    start()
    downloads.downloadManager.resumeDownloads()
    eventually {
      downloads.downloadManager.currentDownloads.firstOrNull()?.state == Download.STATE_STOPPED
    }

    server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(AUDIO)).build())
    cardPresent.value = true

    eventually {
      downloads.downloadManager.currentDownloads.single().state != Download.STATE_STOPPED
    }
  }

  @Test
  fun `a stopped download to the SD card goes on when the card comes back while Voice is open`() {
    chooseSdCard()
    index(books[0], Download.STATE_QUEUED)
    cardPresent.value = false
    start()
    eventually {
      downloads.downloadManager.currentDownloads.firstOrNull()?.state == Download.STATE_STOPPED
    }
    shadowOf(Looper.getMainLooper()).idle()
    downloads.onAppVisible()
    shadowOf(Looper.getMainLooper()).idle()
    val application = shadowOf(context as Application)
    application.clearStartedServices()

    cardPresent.value = true

    eventually {
      application.nextStartedService?.component?.className ==
        AudiobookshelfDownloadService::class.java.name
    }
  }

  @Test
  fun `a pulled and reinserted SD card plays its downloads offline`() {
    chooseSdCard()
    downloaded(books[0])
    server.close()
    start()
    cardPresent.value = false
    assertFailsWith<IOException> { play(books[0]) }

    cardPresent.value = true

    assertContentEquals(AUDIO, play(books[0]))
    assertIs<BookDownloadState.Downloaded>(
      await { downloads.states.first { books[0].id in it } }[books[0].id],
    )
  }

  @Test
  fun `a second catalog download keeps the first request for a queued episode`() {
    val river = streamedBook("podcast://series/river", "https://media.test/guest.mp3")
    val forest = streamedBook("podcast://series/forest", river.currentChapter.id.value)
    downloads =
      AudiobookshelfDownloads(
        context,
        media,
        MemoryBookRepository(river, forest),
        PreferencesStore(preferences),
        mockk(relaxed = true),
        sdCard,
      )
    index(river, Download.STATE_QUEUED)
    start()
    assertIs<BookDownloadState.Downloading>(await { downloads.states.first() }[river.id])

    await { downloads.download(forest.id) }

    val manager = downloads.downloadManager
    eventually { manager.isIdle }
    val request = manager.downloadIndex.getDownload(river.currentChapter.id.value)!!.request
    assertEquals(river.id.value, request.data.decodeToString())
  }

  @Test
  fun `replacing a downloaded file keeps the downloads of other books`() {
    val book = books.first()
    val other = books[1]
    val old = account.chapterId("item0", 1, "old")
    val replacement = book.chapters.single().id
    downloaded(streamedBook(book.id.value, old.value))
    downloaded(other)
    server.close()
    start()

    await { downloads.reconcile(book.id) }

    val index = downloads.downloadManager.downloadIndex
    eventually {
      index.getDownload(old.value) == null && index.getDownload(replacement.value) != null
    }
    assertEquals(
      Download.STATE_COMPLETED,
      index.getDownload(other.chapters.single().id.value)?.state,
    )
    assertContentEquals(AUDIO, play(other))
  }

  @Test
  fun `switching to the SD card removes the 3 downloaded books`() {
    books.forEach { downloaded(it) }
    start()
    assertEquals(3, await { downloads.states.first { it.size == 3 } }.size)

    await { downloads.setStorage(DownloadStorage.SdCard) }

    assertEquals(emptyMap(), await { downloads.states.first() })
    assertEquals(DownloadStorage.SdCard, preferences.value().downloadStorage)
    assertTrue(media.cache()!!.keys.isEmpty())
    assertFalse(phoneFolder.walk().any { it.name.endsWith(".exo") })
  }

  @Test
  fun `a running download stops and is gone after switching to the SD card`() {
    index(books[0], Download.STATE_QUEUED)
    start()
    assertIs<BookDownloadState.Downloading>(
      await { downloads.states.first { it.isNotEmpty() } }[books[0].id],
    )

    await { downloads.setStorage(DownloadStorage.SdCard) }

    assertEquals(emptyMap(), await { downloads.states.first() })
    assertTrue(downloads.downloadManager.currentDownloads.isEmpty())
  }

  @Test
  fun `signing out with downloads on the SD card removes them`() {
    chooseSdCard()
    downloaded(books[0])
    start()
    val _ = await { downloads.states.first { it.isNotEmpty() } }

    await { downloads.removeServerDownloads() }
    // order: the downloads leave the states before their files are gone
    eventually { downloads.downloadManager.downloadIndex.getDownloads().use { it.count == 0 } }

    assertTrue(media.cache()!!.keys.isEmpty())
    assertFalse(cardFolder.walk().any { it.name.endsWith(".exo") })
  }

  @Test
  fun `another account cannot play the previous download when the SD card comes back`() {
    chooseSdCard()
    downloaded(books[0])
    start()
    val _ = await { downloads.states.first { it.isNotEmpty() } }
    server.close()
    cardPresent.value = false
    await {
      val _ = accountStore.updateData { null }
      downloads.removeServerDownloads()
    }
    eventually { downloads.downloadManager.downloadIndex.getDownloads().use { it.count == 0 } }
    val second = account.copy(userId = "second")
    val _ = await { accountStore.updateData { second } }
    cardPresent.value = true

    assertFailsWith<IOException> { play(books[0]) }
    assertFailsWith<IOException> { play(serverBook("item0", second)) }
  }

  @Test
  fun `a queued download can start after renewal only for the same account`() {
    val chapter = books.first().chapters.single().id.value
    val request = DownloadRequest.Builder(chapter, chapter.toUri()).build()
    server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(AUDIO)).build())
    val other = account.copy(loginId = Uuid.random(), userId = "other")
    val _ = await { accountStore.updateData { other } }

    assertFailsWith<IOException> { media.downloader(request, Runnable::run).download(null) }
    assertEquals(0, server.requestCount)

    val renewed = account.copy(loginId = Uuid.random(), accessToken = "renewed")
    val _ = await { accountStore.updateData { renewed } }
    media.downloader(request, Runnable::run).download(null)

    assertEquals("Bearer renewed", server.takeRequest().headers["Authorization"])
    assertContentEquals(AUDIO, play(books.first()))
  }

  @Test
  fun `an expired login still plays its own downloads offline`() {
    downloaded(books[0])
    server.close()
    val _ = await { accountStore.updateData { account.copy(needsLogin = true) } }

    assertContentEquals(AUDIO, play(books[0]))
  }

  @Test
  fun `a player created before signing out cannot open cached audio under a new login`() {
    downloaded(books[0])
    val source = media.playbackDataSourceFactory.createDataSource()
    val _ = await { accountStore.updateData { account.copy(loginId = Uuid.random()) } }

    try {
      assertFailsWith<IOException> {
        source.open(DataSpec(books[0].chapters.single().id.value.toUri()))
      }
    } finally {
      source.close()
    }
  }

  @Test
  fun `an old download without an owner cannot play after the update`() {
    val uri = "abs://item/item0/track/1/ino"
    val cache = media.cache()!!
    val size = AUDIO.size.toLong()
    val span = cache.startReadWrite(uri, 0, size)
    val file = cache.startFile(uri, 0, size)
    file.writeBytes(AUDIO)
    cache.commitFile(file, size)
    cache.releaseHoleSpan(span)

    assertFailsWith<IOException> { play(uri) }
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `a personal episode cannot redirect to a different protocol`() {
    val target = server.url("/redirect").newBuilder().scheme("https").build()
    server.enqueue(MockResponse.Builder().code(302).addHeader("Location", target).build())
    val error = assertFailsWith<InvalidResponseCodeException> { play("rss://one/first") }
    assertEquals(302, error.responseCode)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `a personal feed streams and downloads with its own key and no server token`() {
    val book = streamedBook("podcast://series/rss/one/all", "rss://one/first")
    server.enqueue(MockResponse.Builder().body(Buffer().write(AUDIO)).build())
    assertContentEquals(AUDIO, play(book))
    assertNull(server.takeRequest().headers["Authorization"])
    downloaded(book)
    assertNull(server.takeRequest().headers["Authorization"])
    assertContentEquals(AUDIO, play(book))
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `a free book on the same host plays without an account token`() {
    server.enqueue(MockResponse.Builder().body(Buffer().write(AUDIO)).build())

    assertContentEquals(AUDIO, play(server.url("/free/audio.mp3").toString()))
    assertNull(server.takeRequest().headers["Authorization"])
  }

  private fun chooseSdCard() {
    val _ = await { preferences.updateData { it.copy(downloadStorage = DownloadStorage.SdCard) } }
  }

  private fun downloaded(book: Book) {
    val chapter = book.chapters.single().id.value
    server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(AUDIO)).build())
    val request = DownloadRequest.Builder(chapter, chapter.toUri()).build()
    media.downloader(request, Executors.newSingleThreadExecutor()).download(null)
    index(book, Download.STATE_COMPLETED)
  }

  private fun index(
    book: Book,
    state: Int,
  ) {
    val chapter = book.chapters.single().id.value
    val request =
      DownloadRequest.Builder(chapter, chapter.toUri())
        .setData(book.id.value.encodeToByteArray())
        .build()
    DefaultDownloadIndex(media.databaseProvider)
      .putDownload(Download(request, state, 0, 0, AUDIO.size.toLong(), 0, 0))
  }

  private fun play(book: Book): ByteArray = play(book.chapters.single().id.value)

  private fun play(uri: String): ByteArray {
    val dataSource = media.playbackDataSourceFactory.createDataSource()
    try {
      dataSource.open(DataSpec(uri.toUri()))
      val buffer = ByteArray(AUDIO.size)
      var read = 0
      while (read < buffer.size) {
        val count = dataSource.read(buffer, read, buffer.size - read)
        if (count < 0) break
        read += count
      }
      return buffer.copyOf(read)
    } finally {
      dataSource.close()
    }
  }

  private fun start() {
    await { downloads.start() }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun <T> await(block: suspend () -> T): T {
    shadowOf(Looper.getMainLooper()).idle()
    val result = CoroutineScope(Dispatchers.Main.immediate).async { block() }
    val deadline = System.currentTimeMillis() + 10_000
    while (!result.isCompleted) {
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(5)
      check(System.currentTimeMillis() < deadline)
    }
    return result.getCompleted()
  }

  private fun eventually(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 10_000
    while (!condition()) {
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(5)
      check(System.currentTimeMillis() < deadline)
    }
  }

  private fun <T> Store<T>.value(): T = await { data.first() }

  private companion object {
    val AUDIO = ByteArray(4096) { it.toByte() }
  }
}
