package voice.core.freebooks

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.category
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ChapterRepo
import voice.core.data.rssFeedId
import voice.core.data.store.CurrentBookStore
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult
import voice.core.playback.LivePlaybackState
import voice.core.playback.PlayerController
import voice.core.store.Store

@RunWith(AndroidJUnit4::class)
class AudioSeriesRefreshTest {

  private val server = MockWebServer()
  private val contentRepo = MemoryBookContentRepo()
  private val chapters = mutableMapOf<ChapterId, Chapter>()
  private val chapterRepo =
    mockk<ChapterRepo> {
      coEvery { get(any<ChapterId>()) } answers { chapters[firstArg<ChapterId>()] }
      coEvery { put(any<List<Chapter>>()) } answers
        {
          firstArg<List<Chapter>>().forEach { chapters[it.id] = it }
        }
    }

  // mirror: reads and writes like [BookRepositoryImpl]
  private val bookRepository =
    mockk<BookRepository>().also { repository ->
      coEvery { repository.get(any()) } coAnswers
        {
          contentRepo.get(firstArg())?.let { content ->
            Book(content, content.chapters.map(chapters::getValue), CustomMetadata(content.id))
          }
        }
      coEvery { repository.updateBook(any(), any()) } coAnswers
        {
          val update = secondArg<(BookContent) -> BookContent>()
          contentRepo.get(firstArg())?.let { contentRepo.put(update(it)) }
        }
    }
  private val fileChanges = MemoryFileChangeRepo(contentRepo, chapterRepo)
  private val downloaded = mutableSetOf<ChapterId>()
  private val partial = mutableSetOf<ChapterId>()
  private val downloadStates = MutableStateFlow(emptyMap<BookId, BookDownloadState>())
  private val downloads =
    mockk<ServerDownloads>(relaxUnitFun = true) {
      coEvery { isDownloaded(any(), any()) } answers
        {
          firstArg<ChapterId>() in downloaded ||
            (secondArg<Boolean>() && firstArg<ChapterId>() in partial)
        }
      every { states } returns downloadStates
    }
  private val live = MutableStateFlow<LivePlaybackState?>(null)
  private var pendingLoad = false
  private val playback = FileChangePlayback { ids, save ->
    if (pendingLoad) {
      pendingLoad = false
      return@FileChangePlayback FileChangeResult.Deferred
    }
    val loaded = live.value
    if (loaded != null && loaded.bookId in ids) {
      if (loaded.wantsPlayback) return@FileChangePlayback FileChangeResult.Deferred
      bookRepository.updateBook(loaded.bookId) {
        it.copy(
          status = BookCategory.CURRENT,
          currentChapter = loaded.chapterId,
          positionInChapter = loaded.positionMs,
        )
      }
    }
    if (save()) FileChangeResult.Saved else FileChangeResult.Rejected
  }
  private val playerController =
    mockk<PlayerController>(relaxUnitFun = true) {
      every { livePlaybackStateFlow(any()) } returns live
    }
  private val store = AudioSeriesStore(Store(emptyMap<String, StoredAudioSeries>()))
  private var now = Instant.fromEpochMilliseconds(1_000_000_000)
  private val clock =
    object : Clock {
      override fun now() = now
    }
  private val id = BookId("podcast://series/wolf-359")
  private lateinit var catalog: AudioSeriesCatalog
  private lateinit var refresh: AudioSeriesRefresh
  private lateinit var library: FreeBookLibrary

  @Before
  fun setUp() {
    server.start()
    val list = "en\twolf-359\t${server.url("/wolf")}\tWolf 359\tKinda Evil Genius\tcover"
    catalog = AudioSeriesCatalog(OkHttpClient()) { list.byteInputStream() }
    library =
      FreeBookLibrary(
        contentRepo = contentRepo,
        chapterRepo = chapterRepo,
        fileChanges = fileChanges,
        bookRepository = bookRepository,
        downloads = downloads,
        currentBookStore = CurrentBookStore(Store<BookId?>(null)) { true },
        playerController = playerController,
        playback = playback,
        seriesStore = store,
        clock = clock,
      )
    refresh =
      AudioSeriesRefresh(
        catalog = catalog,
        store = store,
        bookRepository = bookRepository,
        fileChanges = fileChanges,
        downloads = downloads,
        playerController = playerController,
        playback = playback,
        clock = clock,
      )
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `library, a series with 10 chapters, the feed has 11 episodes, open the book, the book has 11 chapters, the place stays`() =
    runTest {
      addSeries(episodes = 10)
      listenTo(episode = 4, position = 90_000)
      server.enqueue(MockResponse(body = feed(*fullEpisodes(11))))

      refresh.refresh(id)

      val content = contentRepo.get(id)!!
      assertEquals(expected = (1..11).map { ChapterId(url("$it")) }, actual = content.chapters)
      assertEquals(expected = ChapterId(url("4")), actual = content.currentChapter)
      assertEquals(expected = 90_000, actual = content.positionInChapter)
      assertEquals(expected = "Episode 11", actual = chapters.getValue(ChapterId(url("11"))).name)
      verify { playerController.refreshSeries(id) }
    }

  @Test
  fun `the same series, opened today already, open the book again, Voice doesn't read the feed again`() =
    runTest {
      addSeries(episodes = 10)
      now += 25.hours
      server.enqueue(MockResponse(body = feed(*fullEpisodes(10))))
      refresh.refresh(id)
      assertEquals(expected = 2, actual = server.requestCount)

      now += 23.hours
      refresh.refresh(id)

      assertEquals(expected = 2, actual = server.requestCount)
    }

  @Test
  fun `a series that was added today doesn't read its feed when the book opens`() = runTest {
    addSeries(episodes = 10)
    now -= 2.hours

    refresh.refresh(id)

    assertEquals(expected = 1, actual = server.requestCount)
  }

  @Test
  fun `a new episode reopens a finished series at the first new episode`() = runTest {
    addSeries(episodes = 10)
    listenTo(episode = 10, position = 600_000, status = BookCategory.FINISHED)
    assertEquals(expected = BookCategory.FINISHED, actual = bookRepository.get(id)!!.category)
    server.enqueue(MockResponse(body = feed(*fullEpisodes(11))))

    refresh.refresh(id)

    val book = bookRepository.get(id)!!
    assertEquals(expected = BookCategory.CURRENT, actual = book.category)
    assertEquals(expected = ChapterId(url("11")), actual = book.content.currentChapter)
    assertEquals(expected = 0L, actual = book.content.positionInChapter)
    assertEquals(expected = 11, actual = book.chapters.size)
  }

  @Test
  fun `a manual finish also starts at the first new episode`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 90_000, status = BookCategory.FINISHED)
    contentRepo.put(contentRepo.get(id)!!.copy(markedCompletedAt = now, lastPlayedAt = now))
    server.enqueue(MockResponse(body = feed(*fullEpisodes(4))))

    refresh.refresh(id)

    val book = bookRepository.get(id)!!
    assertEquals(BookCategory.CURRENT, book.category)
    assertEquals(ChapterId(url("4")), book.content.currentChapter)
    assertEquals(0L, book.content.positionInChapter)
    verify(exactly = 0) { playerController.refreshSeries(id) }
  }

  @Test
  fun `a series heard to the end after a manual finish offers new episodes`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 3, position = 600_000, status = BookCategory.FINISHED)
    contentRepo.put(
      contentRepo.get(id)!!.copy(markedCompletedAt = now - 1.hours, lastPlayedAt = now),
    )
    server.enqueue(MockResponse(body = feed(*fullEpisodes(4))))

    refresh.refresh(id)

    assertEquals(BookCategory.CURRENT, bookRepository.get(id)!!.category)
  }

  @Test
  fun `a series, the feed doesn't load, open the book, the book stays as it is, without a message`() =
    runTest {
      addSeries(episodes = 10)
      listenTo(episode = 4, position = 90_000)
      val before = contentRepo.get(id)
      server.enqueue(MockResponse(code = 500))
      server.enqueue(MockResponse(body = "<html>Sign in to the Wi-Fi</html>"))

      refresh.refresh(id)
      refresh.refresh(id)
      assertEquals(expected = 2, actual = server.requestCount)
      now += 24.hours
      refresh.refresh(id)

      assertEquals(expected = before, actual = contentRepo.get(id))
      verify(exactly = 0) { playerController.refreshSeries(any()) }
      assertEquals(expected = 3, actual = server.requestCount)
    }

  @Test
  fun `a series, the feed removed episode 3, episode 3 is downloaded, open the book, chapter 3 stays and plays`() =
    runTest {
      addSeries(episodes = 5)
      downloaded += ChapterId(url("3"))
      listenTo(episode = 3, position = 90_000)
      server.enqueue(MockResponse(body = feed(*withoutEpisode3())))

      refresh.refresh(id)

      val content = contentRepo.get(id)!!
      assertEquals(expected = (1..5).map { ChapterId(url("$it")) }, actual = content.chapters)
      assertEquals(expected = ChapterId(url("3")), actual = content.currentChapter)
      assertEquals(expected = 90_000, actual = content.positionInChapter)
    }

  @Test
  fun `a series, the feed removed episode 3, no download, the place is in episode 3, open the book, chapter 3 is gone, the place is at the start of episode 4`() =
    runTest {
      addSeries(episodes = 5)
      listenTo(episode = 3, position = 90_000)
      server.enqueue(MockResponse(body = feed(*withoutEpisode3())))

      refresh.refresh(id)

      val content = contentRepo.get(id)!!
      assertEquals(
        expected = listOf(1, 2, 4, 5).map { ChapterId(url("$it")) },
        actual = content.chapters,
      )
      assertEquals(expected = ChapterId(url("4")), actual = content.currentChapter)
      assertEquals(expected = 0, actual = content.positionInChapter)
    }

  @Test
  fun `new episodes follow the existing chapters even if the feed changes order`() = runTest {
    addSeries(episodes = 2)
    listenTo(episode = 2, position = 600_000)
    val episode = FeedEpisode("Episode 3", "3", number = 0)
    server.enqueue(MockResponse(body = feed(episode, *fullEpisodes(2))))

    refresh.refresh(id)

    val content = contentRepo.get(id)!!
    assertEquals((1..3).map { ChapterId(url("$it")) }, content.chapters)
    assertEquals(ChapterId(url("2")), content.currentChapter)
    assertEquals(600_000, content.positionInChapter)
  }

  @Test
  fun `a new episode replaces a removed last episode at the start of the new one`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 3, position = 90_000)
    server.enqueue(
      MockResponse(body = feed(*fullEpisodes(4).filter { it.number != 3 }.toTypedArray())),
    )

    refresh.refresh(id)

    val content = contentRepo.get(id)!!
    assertEquals(ChapterId(url("4")), content.currentChapter)
    assertEquals(0, content.positionInChapter)
  }

  @Test
  fun `a series whose last episode left the feed has its place at the end of what is left`() =
    runTest {
      addSeries(episodes = 3)
      listenTo(episode = 3, position = 90_000)
      server.enqueue(MockResponse(body = feed(*fullEpisodes(2))))

      refresh.refresh(id)

      val content = contentRepo.get(id)!!
      assertEquals(expected = ChapterId(url("2")), actual = content.currentChapter)
      assertEquals(expected = 600_000, actual = content.positionInChapter)
    }

  @Test
  fun `a different episode with the same title does not take the place or bookmarks`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 90_000)
    val bookmark = BookPosition(ChapterId(url("2")), 35_000)
    fileChanges.bookmark = bookmark
    server.enqueue(
      MockResponse(
        body =
          renamedEpisode("new")
            .replace("Renamed new", "Episode 2")
            .replace("<guid>2</guid>", "<guid>other</guid>"),
      ),
    )
    refresh.refresh(id)
    assertEquals(ChapterId(url("3")), contentRepo.get(id)!!.currentChapter)
    assertEquals(0, contentRepo.get(id)!!.positionInChapter)
    assertEquals(bookmark, fileChanges.bookmark)
  }

  @Test
  fun `an episode that moved to a new address keeps the place`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 90_000)
    val moved =
      fullEpisodes(3).map {
        FeedEpisode(it.title, "new/${it.file}", number = it.number, published = it.published)
      }
    server.enqueue(MockResponse(body = feed(*moved.toTypedArray()).replace("<guid>new/", "<guid>")))

    refresh.refresh(id)

    val content = contentRepo.get(id)!!
    assertEquals(expected = (1..3).map { ChapterId(url("new/$it")) }, actual = content.chapters)
    assertEquals(expected = ChapterId(url("new/2")), actual = content.currentChapter)
    assertEquals(expected = 90_000, actual = content.positionInChapter)
  }

  @Test
  fun `a moved episode keeps its chapter number and a downloaded episode is not duplicated`() =
    runTest {
      addSeries(episodes = 3)
      listenTo(episode = 2, position = 90_000)
      downloaded += ChapterId(url("1"))
      server.enqueue(
        MockResponse(
          body =
            feed(
                FeedEpisode("Episode 3", "3", number = 3),
                FeedEpisode("Episode 2", "new/2", number = 2),
                FeedEpisode("Episode 1", "new/1", number = 1),
              )
              .replace("<guid>new/", "<guid>"),
        ),
      )

      refresh.refresh(id)

      val content = contentRepo.get(id)!!
      assertEquals(listOf("1", "new/2", "3").map { ChapterId(url(it)) }, content.chapters)
      assertEquals(ChapterId(url("new/2")), content.currentChapter)
      assertEquals(90_000, content.positionInChapter)
    }

  @Test
  fun `Voice is closed, a new episode appears, no notification and no request`() = runTest {
    addSeries(episodes = 2)
    server.enqueue(MockResponse(body = feed(*fullEpisodes(3))))

    now += 48.hours

    assertEquals(1, server.requestCount)
    assertEquals(2, bookRepository.get(id)!!.chapters.size)
    coVerify(exactly = 0) { downloads.download(any()) }
  }

  @Test
  fun `an episode with a new title and address keeps its place and bookmarks by guid`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 90_000)
    val bookmark = BookPosition(ChapterId(url("2")), 35_000)
    fileChanges.bookmark = bookmark
    server.enqueue(MockResponse(body = renamedEpisode("new")))

    refresh.refresh(id)

    val updated = contentRepo.get(id)!!
    assertEquals(ChapterId(url("new")), updated.currentChapter)
    assertEquals(90_000, updated.positionInChapter)
    assertEquals(1, updated.currentChapterIndex)
    assertEquals(bookmark.copy(chapterId = ChapterId(url("new"))), fileChanges.bookmark)

    now += 25.hours
    server.enqueue(MockResponse(body = renamedEpisode("newer")))
    refresh.refresh(id)
    assertEquals(ChapterId(url("newer")), contentRepo.get(id)!!.currentChapter)
    assertEquals(90_000, contentRepo.get(id)!!.positionInChapter)
  }

  @Test
  fun `a catalog refresh keeps the place and bookmark when a new episode reuses the address`() =
    runTest {
      pauseRiver()
      server.enqueue(MockResponse(body = feed(archive, forest)))

      refresh.refresh(id)

      assertRiverMoved()
    }

  @Test
  fun `adding the series again keeps the place and bookmark when a new episode reuses the address`() =
    runTest {
      pauseRiver()

      val _ = addSeriesAgain(feed(archive, forest))

      assertRiverMoved()
    }

  @Test
  fun `a download keeps its address and the archive stays available when the address is reused`() =
    runTest {
      downloaded += ChapterId(url("latest"))
      checkDownloadedAddress()

      downloaded.clear()
      val archived = ChapterId(url("archive"))
      contentRepo.put(contentRepo.get(id)!!.copy(currentChapter = archived))
      fileChanges.bookmark = BookPosition(archived, 45_000)
      val moved = FeedEpisode("River", "new", number = 1, guid = "story-1")
      refreshNextDay(moved, forest)
      assertEquals(ChapterId(url("new")), contentRepo.get(id)!!.currentChapter)
      assertEquals(BookPosition(ChapterId(url("new")), 45_000), fileChanges.bookmark)
    }

  @Test
  fun `a partial download keeps its address even when the SD card is missing`() = runTest {
    partial += ChapterId(url("latest"))
    checkDownloadedAddress()
  }

  private suspend fun checkDownloadedAddress() {
    pauseRiver()
    server.enqueue(MockResponse(body = feed(archive, forest)))

    refresh.refresh(id)

    val book = bookRepository.get(id)!!
    val original = ChapterId(url("latest"))
    assertEquals(listOf(original, ChapterId(url("archive"))), book.content.chapters)
    assertEquals("River", book.currentChapter.name)
    assertEquals(original, book.currentChapter.id)
    assertEquals(BookPosition(original, 35_000), fileChanges.bookmark)
  }

  @Test
  fun `a shared GUID cannot give the bookmark to a later episode at the same address`() = runTest {
    pauseRiver()
    val copy = FeedEpisode("Another", "other", number = 3, guid = "story-1")
    server.enqueue(MockResponse(body = feed(archive, forest, copy)))
    refresh.refresh(id)
    val original = BookPosition(ChapterId(url("latest")), 35_000)
    assertEquals(original, fileChanges.bookmark)

    refreshNextDay(forest)
    refreshNextDay(forest, copy)
    assertEquals(original, fileChanges.bookmark)

    val latest = FeedEpisode("Rain", "latest", number = 4, guid = "story-4")
    refreshNextDay(archive, movedForest, copy, latest)
    assertEquals(original, fileChanges.bookmark)
  }

  @Test
  fun `adding the series again with a shared GUID keeps a later move from taking the bookmark`() =
    runTest {
      pauseRiver()
      val copy = FeedEpisode("Another", "other", number = 3, guid = "story-1")
      val _ = addSeriesAgain(feed(archive, forest, copy))

      refreshNextDay(river, movedForest)

      assertEquals(BookPosition(ChapterId(url("latest")), 35_000), fileChanges.bookmark)
    }

  @Test
  fun `a bookmark made after adding a replacement episode follows its own GUID`() = runTest {
    pauseRiver()
    val book = addSeriesAgain(feed(forest))
    fileChanges.bookmark = BookPosition(book.currentChapter.id, 45_000)

    refreshNextDay(movedForest)

    assertEquals(BookPosition(ChapterId(url("trees")), 45_000), fileChanges.bookmark)
  }

  @Test
  fun `two known addresses can start sharing a GUID`() = runTest {
    pauseRiver(FeedEpisode("Earlier", "other", number = 2))
    val other = FeedEpisode("Another", "other", number = 2, guid = "story-1")
    refreshNextDay(river, other)

    refreshNextDay(FeedEpisode("Another", "new", number = 2, guid = "story-1"))

    assertEquals(BookPosition(ChapterId(url("latest")), 35_000), fileChanges.bookmark)
  }

  @Test
  fun `a catalog refresh does not assume an address without a GUID belongs to a new episode`() =
    runTest {
      pauseRiver()
      val missing = FeedEpisode("River", "latest", number = 2, guid = null)
      server.enqueue(MockResponse(body = feed(archive, missing)))

      refresh.refresh(id)

      val book = bookRepository.get(id)!!
      assertEquals(ChapterId(url("latest")), book.currentChapter.id)
      assertEquals(BookPosition(book.currentChapter.id, 35_000), fileChanges.bookmark)
    }

  @Test
  fun `adding the series again cannot move a bookmark to an existing episode without a GUID`() =
    runTest {
      pauseRiver(FeedEpisode("Earlier", "archive", number = 2, guid = null))

      val book = addSeriesAgain(feed(archive, forest))

      assertEquals(ChapterId(url("latest")), book.currentChapter.id)
      assertEquals(BookPosition(book.currentChapter.id, 35_000), fileChanges.bookmark)
    }

  private val river = FeedEpisode("River", "latest", number = 1, guid = "story-1")
  private val archive = FeedEpisode("River", "archive", number = 1, guid = "story-1")
  private val forest = FeedEpisode("Forest", "latest", number = 2, guid = "story-2")
  private val movedForest = FeedEpisode("Forest", "trees", number = 2, guid = "story-2")

  private suspend fun refreshNextDay(vararg episodes: FeedEpisode) {
    now += 25.hours
    server.enqueue(MockResponse(body = feed(*episodes)))
    refresh.refresh(id)
  }

  private suspend fun pauseRiver(vararg others: FeedEpisode) {
    server.enqueue(MockResponse(body = feed(river, *others)))
    val series = catalog.series(FreeBookLanguage.English)!!.single()
    val _ = library.add(catalog.detail(series)!!)
    val saved =
      contentRepo.get(id)!!.copy(status = BookCategory.CURRENT, positionInChapter = 90_000)
    contentRepo.put(saved)
    fileChanges.bookmark = BookPosition(saved.currentChapter, 35_000)
    now += 25.hours
  }

  private suspend fun assertRiverMoved() {
    val book = bookRepository.get(id)!!
    val moved = ChapterId(url("archive"))
    assertEquals(moved, book.currentChapter.id)
    assertEquals(90_000, book.positionInChapter)
    assertEquals(BookPosition(moved, 35_000), fileChanges.bookmark)
    assertEquals(listOf(moved, ChapterId(url("latest"))), book.content.chapters)
    assertEquals(listOf("River", "Forest"), book.chapters.map { it.name })
  }

  @Test
  fun `a moved episode uses the last position on pause`() = runTest {
    addSeries(episodes = 3)
    val old = ChapterId(url("2"))
    chapters[old] = chapters.getValue(old).copy(duration = 700_000)
    listenTo(episode = 2, position = 590_000)
    val playing = LivePlaybackState(id, old, 599_000, true, 1F)
    live.value = playing
    server.enqueue(MockResponse(body = renamedEpisode("new")))

    val change = async { refresh.refresh(id) }
    live.subscriptionCount.first { it > 0 }
    assertEquals(ChapterId(url("2")), contentRepo.get(id)!!.currentChapter)
    live.value = playing.copy(isPlaying = false, wantsPlayback = false, positionMs = 610_000)
    change.await()

    val book = bookRepository.get(id)!!
    assertEquals(ChapterId(url("new")), book.currentChapter.id)
    assertEquals(610_000, book.positionInChapter)
    assertEquals(700_000, book.currentChapter.duration)
    verify(exactly = 0) { playerController.refreshSeries(id) }
  }

  @Test
  fun `a pending load while paused gives the player time before another attempt`() = runTest {
    addSeries(episodes = 3)
    live.value = LivePlaybackState(id, ChapterId(url("2")), 90_000, false, 1F)
    pendingLoad = true
    server.enqueue(MockResponse(body = renamedEpisode("new")))

    val start = testScheduler.currentTime
    refresh.refresh(id)

    assertTrue(testScheduler.currentTime > start)
    assertEquals(ChapterId(url("new")), contentRepo.get(id)!!.currentChapter)
  }

  @Test
  fun `an episode downloaded before pause keeps its file`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 90_000)
    val playing = LivePlaybackState(id, ChapterId(url("2")), 111_000, true, 1F)
    live.value = playing
    server.enqueue(MockResponse(body = renamedEpisode("new")))

    val change = async { refresh.refresh(id) }
    live.subscriptionCount.first { it > 0 }
    downloaded += playing.chapterId
    live.value = playing.copy(isPlaying = false, wantsPlayback = false)
    change.await()

    assertEquals(playing.chapterId, contentRepo.get(id)!!.currentChapter)
    assertEquals(3, contentRepo.get(id)!!.chapters.size)
  }

  @Test
  fun `a download canceled before pause stays canceled`() = runTest {
    addSeries(episodes = 3)
    val playing = LivePlaybackState(id, ChapterId(url("2")), 111_000, true, 1F)
    live.value = playing
    downloadStates.value = mapOf(id to BookDownloadState.Downloading(0.5F, 500, 1000, null))
    server.enqueue(MockResponse(body = renamedEpisode("new")))

    val change = async { refresh.refresh(id) }
    live.subscriptionCount.first { it > 0 }
    downloadStates.value = emptyMap()
    live.value = playing.copy(isPlaying = false, wantsPlayback = false)
    change.await()

    assertEquals(ChapterId(url("new")), contentRepo.get(id)!!.currentChapter)
    coVerify(exactly = 0) { downloads.download(id) }
  }

  @Test
  fun `a renamed download keeps its file until the listener removes the download`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 90_000)
    downloaded += ChapterId(url("2"))
    server.enqueue(MockResponse(body = renamedEpisode("new")))
    refresh.refresh(id)
    assertEquals(3, contentRepo.get(id)!!.chapters.size)
    assertEquals(ChapterId(url("2")), contentRepo.get(id)!!.currentChapter)

    downloaded.clear()
    now += 25.hours
    server.enqueue(MockResponse(body = renamedEpisode("new")))
    refresh.refresh(id)
    assertEquals(ChapterId(url("new")), contentRepo.get(id)!!.currentChapter)
    assertEquals(90_000, contentRepo.get(id)!!.positionInChapter)
  }

  @Test
  fun `a moved episode keeps a place past the feed duration`() = runTest {
    pausePastFeedDuration()
    server.enqueue(MockResponse(body = renamedEpisode("new")))

    refresh.refresh(id)

    val book = bookRepository.get(id)!!
    assertEquals(ChapterId(url("new")), book.currentChapter.id)
    assertEquals(650_000, book.positionInChapter)
    assertEquals(700_000, book.currentChapter.duration)
  }

  @Test
  fun `adding a series again keeps a place past the feed duration`() = runTest {
    pausePastFeedDuration()

    val book = addSeriesAgain(renamedEpisode("2"))

    assertEquals(ChapterId(url("2")), book.currentChapter.id)
    assertEquals(650_000, book.positionInChapter)
    assertEquals(700_000, book.currentChapter.duration)
  }

  private suspend fun pausePastFeedDuration() {
    addSeries(episodes = 3)
    val episode = ChapterId(url("2"))
    chapters[episode] = chapters.getValue(episode).copy(duration = 700_000)
    listenTo(episode = 2, position = 650_000)
  }

  @Test
  fun `a moved episode accepts a longer duration from the feed`() = runTest {
    pausePastFeedDuration()
    server.enqueue(MockResponse(body = renamedEpisode("new", duration = "800")))

    refresh.refresh(id)

    val book = bookRepository.get(id)!!
    assertEquals(650_000, book.positionInChapter)
    assertEquals(800_000, book.currentChapter.duration)
  }

  @Test
  fun `an unplayed episode takes a shorter duration when it moves`() = runTest {
    addSeries(episodes = 3)
    server.enqueue(MockResponse(body = renamedEpisode("new", duration = "500")))

    refresh.refresh(id)

    assertEquals(500_000, chapters.getValue(ChapterId(url("new"))).duration)
  }

  @Test
  fun `adding a series again accepts a shorter duration that still covers the place`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 100_000)

    val book = addSeriesAgain(renamedEpisode("2", duration = "500"))

    assertEquals(100_000, book.positionInChapter)
    assertEquals(500_000, book.currentChapter.duration)
  }

  @Test
  fun `a moved episode keeps its measured length when the feed omits it`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 90_000)
    val old = ChapterId(url("2"))
    chapters[old] = chapters.getValue(old).copy(duration = 700_000)
    fileChanges.bookmark = BookPosition(old, 650_000)
    server.enqueue(MockResponse(body = renamedEpisode("new", duration = null)))

    refresh.refresh(id)

    val book = bookRepository.get(id)!!
    assertEquals(ChapterId(url("new")), book.currentChapter.id)
    assertEquals(700_000, book.currentChapter.duration)
    assertEquals(90_000, book.content.positionInChapter)
    assertEquals(BookPosition(book.currentChapter.id, 650_000), fileChanges.bookmark)
  }

  @Test
  fun `adding a removed series again keeps the place when the episode moved`() = runTest {
    addSeries(episodes = 3)
    listenTo(episode = 2, position = 90_000)

    val book = addSeriesAgain(renamedEpisode("new", duration = null))

    assertEquals(ChapterId(url("new")), book.currentChapter.id)
    assertEquals(90_000, book.positionInChapter)
    assertEquals(600_000, book.currentChapter.duration)
  }

  private suspend fun addSeriesAgain(feed: String): Book {
    library.remove(id)
    server.enqueue(MockResponse(body = feed))
    val wolf = catalog.series(FreeBookLanguage.English)!!.single()
    val _ = library.add(catalog.detail(wolf)!!)
    return bookRepository.get(id)!!
  }

  private fun renamedEpisode(file: String, duration: String? = "600") =
    feed(
        FeedEpisode("Episode 3", "3", number = 3),
        FeedEpisode("Renamed $file", file, number = 2, duration = duration),
        FeedEpisode("Episode 1", "1", number = 1),
      )
      .replace("<guid>$file</guid>", "<guid>2</guid>")

  @Test
  fun `a stored episode keeps the length the player found`() = runTest {
    addSeries(episodes = 2)
    val withAds = chapters.getValue(ChapterId(url("1"))).copy(duration = 700_000)
    chapters[withAds.id] = withAds
    server.enqueue(MockResponse(body = feed(*fullEpisodes(3))))

    refresh.refresh(id)

    assertEquals(expected = withAds, actual = chapters.getValue(withAds.id))
  }

  @Test
  fun `a book that plays goes on and gets the new episode`() = runTest {
    addSeries(episodes = 2)
    live.value = LivePlaybackState(id, ChapterId(url("2")), 111_000, true, 1F)
    server.enqueue(MockResponse(body = feed(*fullEpisodes(3))))

    refresh.refresh(id)

    assertEquals(expected = 3, actual = contentRepo.get(id)!!.chapters.size)
    verify { playerController.refreshSeries(id) }
  }

  @Test
  fun `a series available offline only through another series adds new episodes without downloading them`() =
    runTest {
      addSeries(episodes = 2)
      downloadStates.value =
        mapOf(id to BookDownloadState.Downloaded(bytes = 2000, onlyFromOtherSeries = true))
      server.enqueue(MockResponse(body = feed(*fullEpisodes(3))))

      refresh.refresh(id)

      assertEquals(3, contentRepo.get(id)!!.chapters.size)
      coVerify(exactly = 0) { downloads.download(any()) }
    }

  @Test
  fun `a downloaded series downloads its new episode`() = runTest {
    addSeries(episodes = 2)
    downloadStates.value = mapOf(id to BookDownloadState.Downloaded(bytes = 2000))
    server.enqueue(MockResponse(body = feed(*fullEpisodes(3))))

    refresh.refresh(id)

    coVerify { downloads.download(id) }
  }

  @Test
  fun `a series without a download downloads nothing, and a feed without a change changes nothing`() =
    runTest {
      addSeries(episodes = 2)
      server.enqueue(MockResponse(body = feed(*fullEpisodes(2))))
      val before = contentRepo.get(id)

      refresh.refresh(id)

      assertEquals(expected = before, actual = contentRepo.get(id))
      coVerify(exactly = 0) { downloads.download(any()) }
      verify(exactly = 0) { playerController.refreshSeries(any()) }
    }

  @Test
  fun `a series the list dropped reads the feed it was added with`() = runTest {
    addSeries(episodes = 2)
    val dropped =
      AudioSeriesRefresh(
        catalog = AudioSeriesCatalog(OkHttpClient()) { "".byteInputStream() },
        store = store,
        bookRepository = bookRepository,
        fileChanges = fileChanges,
        downloads = downloads,
        playerController = playerController,
        playback = playback,
        clock = clock,
      )
    now += 25.hours
    server.enqueue(MockResponse(body = feed(*fullEpisodes(3))))

    dropped.refresh(id)

    assertEquals(expected = 3, actual = contentRepo.get(id)!!.chapters.size)
    assertEquals(expected = "cover", actual = store.data.first().getValue("wolf-359").coverUrl)
  }

  @Test
  fun `a book that is no series reads no feed`() = runTest {
    refresh.refresh(BookId("content://folder/emma"))

    assertEquals(expected = 0, actual = server.requestCount)
  }

  private val personalUrl = "https://example.org/stories?secret=one"
  private val host = mockk<AudioSeriesCatalog>()
  private val rss by lazy {
    RssLibrary(
      ApplicationProvider.getApplicationContext(),
      host,
      library,
      store,
      contentRepo,
      refresh,
      clock,
    )
  }

  private fun stories(count: Int, url: String = personalUrl): RssFeed =
    RssFeed(
      url,
      "Stories",
      "Publisher",
      null,
      (1..count).map { number ->
        FreeBookChapter(
          "https://example.org/$number.mp3?token=${url.substringAfter('=')}",
          "Story $number",
          1.hours,
          42L,
          "$number",
          season = (number - 1) % 2 + 1,
        )
      },
      serial = false,
    )

  private suspend fun addSeries(
    feed: RssFeed,
    season: Int? = null,
    follow: Boolean = true,
  ): BookId {
    val episodes = feed.episodes.filter { season == null || it.season == season }
    return rss
      .save(
        RssCatalog(feed),
        RssChoice(episodes, scope = RssFollow(feed.title, season), follow = follow),
      )
      .first()
  }

  @Test
  fun `a personal feed opens without a request and never counts as a catalog series`() = runTest {
    val feed = stories(4)
    val first = addSeries(feed)
    assertEquals(mapOf(first.rssFeedId!! to feed.title), library.rssSources.first())
    assertEquals(
      listOf(RssSource(first.rssFeedId!!, "Stories", "Publisher", 2)),
      library.savedFeeds.first(),
    )
    assertEquals("Stories", library.moreFromFeed(contentRepo.get(first)!!).first())
    assertTrue(library.ids.first().isEmpty())
    assertFalse(library.hasBooks.first())
    assertFalse(library.isFirstFreeBook(first))
    assertEquals(2, contentRepo.all().size)
    now += 25.hours
    refresh.refresh(first)
    assertEquals(0, server.requestCount)
    coVerify(exactly = 0) {
      val _ = host.preview(any())
    }
    verify(exactly = 0) { playerController.refreshSeries(any()) }
  }

  @Test
  fun `a feed that contains just this book has no further episodes`() = runTest {
    val book = addSeries(stories(1))
    assertNull(library.moreFromFeed(contentRepo.get(book)!!).first())
    assertEquals(1, library.savedFeeds.first().single().bookCount)
  }

  @Test
  fun `the same link opens an existing book and different links with the same title stay separate`() =
    runTest {
      val feed = stories(2)
      val first = addSeries(feed)
      assertEquals(first, assertIs<RssPreview.Existing>(rss.preview(" $personalUrl#top ")).id)
      assertEquals(first, addSeries(feed))
      val other = stories(2, "https://example.org/stories?secret=two")
      val second = addSeries(other)
      assertNotEquals(first.rssFeedId, second.rssFeedId)
      assertEquals(2, library.rssSources.first().size)
      assertEquals(listOf(2, 2), library.savedFeeds.first().map { it.bookCount })
      assertEquals(4, contentRepo.all().size)
      assertEquals(4, chapters.size)
    }

  @Test
  fun `a link from an active catalog series opens it without reading the feed`() = runTest {
    val series = FreeBook("wolf-359", "Stories", null, personalUrl, "")
    val book = library.add(FreeBookDetail(series, stories(2).episodes))
    assertEquals(book, assertIs<RssPreview.Existing>(rss.preview(personalUrl)).id)
    coVerify(exactly = 0) {
      val _ = host.preview(any())
    }
  }

  @Test
  fun `manual refresh from an individual book updates the entire feed and reopens finished books`() =
    runTest {
      val feed = stories(4)
      val first = addSeries(feed)
      val before = contentRepo.get(first)!!
      val single = contentRepo.all().last()
      contentRepo.put(before.copy(status = BookCategory.FINISHED))
      downloadStates.value = mapOf(first to BookDownloadState.Downloaded(bytes = 84))
      coEvery { host.preview(personalUrl) } returns RssPreview.Ready(stories(6))

      assertEquals(RssChanges(2, 0, 0), rss.refresh(single.id.rssFeedId!!))
      val updated = contentRepo.get(first)!!
      assertEquals(2, contentRepo.all().size)
      assertEquals(before.chapters, updated.chapters.take(2))
      assertEquals(3, updated.chapters.size)
      assertEquals(updated.chapters.last(), updated.currentChapter)
      assertEquals(0L, updated.positionInChapter)
      assertEquals(BookCategory.CURRENT, updated.status)
      assertEquals(3, contentRepo.get(single.id)!!.chapters.size)
      coVerify(exactly = 1) { downloads.download(first) }
      coVerify(exactly = 1) {
        val _ = host.preview(personalUrl)
      }
      assertEquals(RssChanges(0, 0, 0), rss.refresh(first.rssFeedId!!))
      assertEquals(2, contentRepo.all().size)
      assertEquals(updated, contentRepo.get(first))
    }

  @Test
  fun `a personal feed reuses an address and the saved episode keeps its place and bookmark`() =
    checkReusedAddress(follow = false)

  @Test
  fun `a personal feed reuses an address and a followed season adds the new episode once`() =
    checkReusedAddress(follow = true)

  private fun personalFeed(vararg episodes: FreeBookChapter) =
    RssFeed(personalUrl, "Stories", null, null, episodes.toList(), serial = false)

  private fun checkReusedAddress(follow: Boolean) = runTest {
    val river =
      FreeBookChapter(url("latest"), "River", 10.minutes, 42, "story-a", season = 1, number = 1)
    val book = addSeries(personalFeed(river), follow = follow)
    val saved =
      contentRepo
        .get(book)!!
        .copy(status = BookCategory.CURRENT, positionInChapter = 90_000, lastPlayedAt = now)
    contentRepo.put(saved)
    fileChanges.bookmark = BookPosition(saved.currentChapter, 35_000)
    val archive = river.copy(url = url("archive/one"))
    val forest = river.copy(name = "Forest", guid = "story-b", number = 2)
    coEvery { host.preview(personalUrl) } returns RssPreview.Ready(personalFeed(archive, forest))

    repeat(2) {
      checkNotNull(rss.refresh(book.rssFeedId!!))
      val updated = contentRepo.get(book)!!
      assertEquals(archive.url, store.episodeUrl(updated.currentChapter.value))
      assertEquals(90_000, updated.positionInChapter)
      assertEquals(BookPosition(updated.currentChapter, 35_000), fileChanges.bookmark)
      val expected = if (follow) listOf(archive.url, forest.url) else listOf(archive.url)
      assertEquals(expected, updated.chapters.map { store.episodeUrl(it.value) })
    }
  }

  @Test
  fun `a moved episode cannot take an address already saved without a GUID`() = runTest {
    val first = FreeBookChapter(url("one"), "River", 10.minutes, 42, "first", season = 1)
    val second = first.copy(url = url("two"), name = "Forest", guid = null)
    val book = addSeries(personalFeed(first, second))
    val saved = contentRepo.get(book)!!
    val updated = personalFeed(second.copy(guid = first.guid))
    coEvery { host.preview(personalUrl) } returns RssPreview.Ready(updated)

    checkNotNull(rss.refresh(book.rssFeedId!!))
    assertEquals(listOf(first.url, second.url), saved.chapters.map { store.episodeUrl(it.value) })
  }

  @Test
  fun `an unrelated story stays in the catalog on manual refresh`() = runTest {
    val feed = stories(4)
    val id = addSeries(feed)
    val updated =
      RssFeed(
        feed.url,
        feed.title,
        null,
        null,
        feed.episodes + stories(5).episodes.last().copy(name = "Special", season = null),
        serial = false,
      )
    coEvery { host.preview(personalUrl) } returns RssPreview.Ready(updated)
    assertEquals(RssChanges(0, 0, 1), rss.refresh(id.rssFeedId!!))
    assertEquals(RssChanges(0, 0, 0), rss.refresh(id.rssFeedId!!))
    assertEquals(2, contentRepo.all().size)
    assertEquals(5, rss.catalog(id.rssFeedId!!)!!.feed.episodes.size)
  }

  @Test
  fun `an unrelated replacement leaves every book and the original feed intact`() = runTest {
    val feed = stories(4)
    val first = addSeries(feed)
    val before = contentRepo.all()
    val stored = store.data.first()
    val other =
      RssFeed(
        "https://elsewhere.test/other",
        "Stories",
        null,
        null,
        listOf(FreeBookChapter("https://elsewhere.test/1.mp3", "Story 1", 1.hours, 42)),
        serial = false,
      )
    assertFalse(rss.replace(first.rssFeedId!!, other))
    assertEquals(stored, store.data.first())
    assertEquals(before, contentRepo.all())
  }

  @Test
  fun `a full disk during import does not add a broken book`() = runTest {
    val feed = stories(4)
    coEvery { chapterRepo.put(any<List<Chapter>>()) } throws
      android.database.sqlite.SQLiteFullException()
    assertTrue(rss.save(RssCatalog(feed), RssChoice(feed.episodes, "Book")).isEmpty())
    assertTrue(contentRepo.all().isEmpty())
    assertTrue(library.rssSources.first().isEmpty())
    assertTrue(store.data.first().isEmpty())
  }

  @Test
  fun `a failed refresh leaves books alone and a replacement link keeps the place and download keys`() =
    runTest {
      val feed = stories(4)
      val first = addSeries(feed)
      val before =
        contentRepo
          .get(first)!!
          .copy(status = BookCategory.CURRENT, positionInChapter = 37000, lastPlayedAt = now)
      contentRepo.put(before)
      fileChanges.bookmark = BookPosition(before.currentChapter, 1234)
      val books = contentRepo.all()
      coEvery { host.preview(personalUrl) } returns RssPreview.Unavailable
      assertEquals(null, rss.refresh(first.rssFeedId!!))
      assertEquals(books, contentRepo.all())
      val replacement = stories(4, "https://example.org/new?secret=two")
      assertTrue(rss.replace(first.rssFeedId!!, replacement))
      assertEquals(books, contentRepo.all())
      assertEquals(BookPosition(before.currentChapter, 1234), fileChanges.bookmark)
      assertFalse(before.currentChapter.value.contains("secret"))
      assertEquals(replacement.episodes.first().url, store.episodeUrl(before.currentChapter.value))
      assertEquals(first, assertIs<RssPreview.Existing>(rss.preview(replacement.url)).id)
    }

  @Test
  fun `season two grows and season three stays in the feed until I choose the entire series`() =
    runTest {
      val feed = stories(4)
      val book = addSeries(feed, season = 2)
      val source = book.rssFeedId!!
      val selection = rss.catalog(source)!!
      assertEquals(1, selection.books.size)
      assertEquals(2, selection.owners.size)
      assertEquals("Publisher", library.savedFeeds.first().single().author)
      assertEquals("Stories", contentRepo.get(book)!!.metadata.series)
      assertEquals("2", contentRepo.get(book)!!.metadata.part)
      val next = stories(6).episodes.toMutableList()
      next[4] = next[4].copy(season = 3)
      coEvery { host.preview(personalUrl) } returns
        RssPreview.Ready(RssFeed(personalUrl, feed.title, null, null, next, serial = false))
      assertEquals(RssChanges(1, 0, 1), rss.refresh(source))
      assertNull(library.savedFeeds.first().single().author)
      assertEquals(3, contentRepo.get(book)!!.chapters.size)
      val current = rss.catalog(source)!!
      val series = RssFollow(feed.title)
      val all = rss.save(current, RssChoice(current.feed.episodes, scope = series, follow = true))
      assertEquals(3, all.size)
      assertEquals(setOf(series), rss.catalog(source)!!.follows)
      assertEquals(6, contentRepo.all().flatMap { it.chapters }.distinct().size)
    }

  @Test
  fun `the whole series gets a new season and turning off refresh keeps every chapter`() = runTest {
    val feed = stories(4)
    val id = addSeries(feed).rssFeedId!!
    val next = stories(5).episodes.toMutableList()
    next[4] = next[4].copy(season = 3)
    coEvery { host.preview(personalUrl) } returns
      RssPreview.Ready(RssFeed(personalUrl, feed.title, null, null, next, serial = false))
    assertEquals(RssChanges(0, 1, 0), rss.refresh(id))
    val current = rss.catalog(id)!!
    val before = contentRepo.all()
    assertEquals(3, before.size)
    assertEquals(
      3,
      rss.save(current, RssChoice(current.feed.episodes, scope = RssFollow(feed.title))).size,
    )
    assertTrue(rss.catalog(id)!!.follows.isEmpty())
    coEvery { host.preview(personalUrl) } returns RssPreview.Ready(stories(7))
    val _ = rss.refresh(id)
    assertEquals(before, contentRepo.all())
  }

  @Test
  fun `my book keeps the order and only adds chapters I choose from its own feed`() = runTest {
    val feed = stories(5)
    val choice = RssChoice(listOf(feed.episodes[2], feed.episodes[0]), "My book")
    val id = rss.save(RssCatalog(feed), choice).single()
    val catalog = rss.catalog(id.rssFeedId!!)!!
    assertEquals("My book", catalog.books[id])
    assertEquals(5, catalog.feed.episodes.size)
    assertEquals(emptySet(), catalog.follows)
    val order = listOf(3, 1, 5, 2)
    val chaptersToAdd = order.map { catalog.feed.episodes[it - 1] }
    val append = RssChoice(chaptersToAdd, appendTo = id)
    assertEquals(listOf(id), rss.save(catalog, append))
    assertEquals(listOf(id), rss.save(catalog, append))
    assertEquals(
      order.map { "Story $it" },
      contentRepo.get(id)!!.chapters.map { chapters.getValue(it).name },
    )
    assertTrue(rss.save(catalog, append.copy(appendTo = BookId("other"))).isEmpty())
    assertEquals(1, contentRepo.all().size)
    coVerify(exactly = 0) {
      val _ = host.preview(any())
    }
  }

  @Test
  fun `adding the other seasons without following keeps my earlier season choice`() = runTest {
    val feed = stories(4)
    val id = addSeries(feed, season = 1).rssFeedId!!
    val current = rss.catalog(id)!!
    val choice = RssChoice(current.feed.episodes, scope = RssFollow(feed.title))
    assertEquals(2, rss.save(current, choice).size)
    assertEquals(setOf(RssFollow(feed.title, 1)), rss.catalog(id)!!.follows)
    coEvery { host.preview(personalUrl) } returns RssPreview.Ready(stories(6))
    assertEquals(RssChanges(1, 0, 0), rss.refresh(id))
    assertEquals(
      mapOf("1" to 3, "2" to 2),
      contentRepo.all().associate { requireNotNull(it.metadata.part) to it.chapters.size },
    )
  }

  @Test
  fun `old channel labels with links stay out of the sources and the player`() = runTest {
    val book = addSeries(stories(2))
    val id = book.rssFeedId!!
    val unsafe = "Radio http://example.org/stories?secret=one"
    store.updateData { entries ->
      val stored = entries.getValue("rss/$id")
      entries + ("rss/$id" to stored.copy(rss = stored.rss!!.copy(title = unsafe, author = unsafe)))
    }

    assertEquals(RssSource(id, "RSS", null, 2), library.savedFeeds.first().single())
    assertEquals("RSS", library.moreFromFeed(contentRepo.get(book)!!).first())
    assertEquals("RSS", rss.catalog(id)!!.feed.title)
  }

  @Test
  fun `a saved feed hides links in episode and book names and can still add a story`() = runTest {
    val book = addSeries(stories(2), season = 1)
    val id = book.rssFeedId!!
    val unsafe = "Visit http://example.org/stories?secret=one"
    val content = contentRepo.get(book)!!
    contentRepo.put(content.copy(metadata = content.metadata.copy(name = unsafe)))
    store.updateData { entries ->
      val stored = entries.getValue("rss/$id")
      val old = stored.rss!!
      val episodes = old.episodes.map { it.copy(name = unsafe) }
      entries + ("rss/$id" to stored.copy(rss = old.copy(episodes = episodes)))
    }

    val catalog = rss.catalog(id)!!
    assertEquals("Stories", catalog.books.getValue(book))
    assertTrue(catalog.feed.episodes.all { it.name.isEmpty() })
    val next = catalog.feed.episodes.single { it.url !in catalog.owners }
    val added = rss.save(catalog, RssChoice(listOf(next))).single()
    assertEquals("Stories", contentRepo.get(added)!!.metadata.name)
    assertTrue(chapters.getValue(ChapterId(next.url)).name.isNullOrEmpty())
  }

  @Test
  fun `hiding an old channel link keeps the follow and adds to the saved season`() = runTest {
    val book = addSeries(stories(4), season = 1)
    val id = book.rssFeedId!!
    val unsafe = "Visit http://host.test/feed?secret=one"
    val content = contentRepo.get(book)!!
    contentRepo.put(
      content.copy(
        chapters = content.chapters.take(1),
        metadata = content.metadata.copy(series = unsafe),
      ),
    )
    store.updateData { entries ->
      val stored = entries.getValue("rss/$id")
      val old = stored.rss!!.copy(title = unsafe, follows = setOf(RssFollow(unsafe, 1)))
      entries + ("rss/$id" to stored.copy(rss = old))
    }

    val catalog = rss.catalog(id)!!
    val season = RssFollow(catalog.feed.title, 1)
    assertTrue(season in catalog.follows)
    assertEquals(book, catalog.seasons[season])
    val choice = RssChoice(catalog.feed.episodes, scope = season, follow = true)
    assertEquals(listOf(book), rss.save(catalog, choice))
    assertEquals(content.chapters, contentRepo.get(book)!!.chapters)
    val next = stories(6)
    coEvery { host.preview(personalUrl) } returns
      RssPreview.Ready(RssFeed(next.url, "RSS", next.author, null, next.episodes, next.serial))
    val _ = rss.refresh(id)
    assertEquals(3, contentRepo.get(book)!!.chapters.size)
    assertEquals(1, contentRepo.all().size)
  }

  @Test
  fun `the old layout still opens and refresh fills the catalog without adding books`() = runTest {
    val feed = stories(2)
    val id = addSeries(feed).rssFeedId!!
    val stored = store.data.first().getValue("rss/$id")
    val previous = requireNotNull(stored.rss)
    val json =
      """{"title":"Stories","layout":{"bySeason":true},"urls":${Json.encodeToString(previous.urls)}}"""
    store.updateData {
      it + ("rss/$id" to stored.copy(rss = Json.decodeFromString<StoredRss>(json)))
    }
    val books = contentRepo.all()
    val chapter = books.first().chapters.first()
    chapters[chapter] = chapters.getValue(chapter).copy(name = "http://host.test/private")
    val episodes = rss.catalog(id)!!.feed.episodes
    assertEquals(2, episodes.size)
    assertEquals("", episodes.single { it.url == chapter.value }.name)
    assertEquals("Stories", library.moreFromFeed(books.first()).first())
    coEvery { host.preview(personalUrl) } returns RssPreview.Ready(stories(6))
    val _ = rss.refresh(id)
    assertEquals(6, rss.catalog(id)!!.feed.episodes.size)
    assertEquals(books, contentRepo.all())
    val updated = store.data.first()
    assertEquals(
      updated,
      Json.decodeFromString<Map<String, StoredAudioSeries>>(Json.encodeToString(updated)),
    )
  }

  @Test
  fun `a different recording of episode three stays available without reopening the season`() =
    runTest {
      val chapter = FreeBookChapter("https://example.org/3", "Mia (S02F03)", 1.hours, 42, "first")
      fun feed(episodes: List<FreeBookChapter>) =
        RssFeed(personalUrl, "Mia", null, null, episodes, serial = false)
      val part = feed(listOf(chapter))
      val book =
        rss
          .save(
            RssCatalog(part),
            RssChoice(part.episodes, scope = RssFollow("Mia", 2), follow = true),
          )
          .single()
      val id = book.rssFeedId!!
      val finished = contentRepo.get(book)!!.copy(status = BookCategory.FINISHED)
      contentRepo.put(finished)
      val second = chapter.copy(url = "https://example.org/new", guid = "second")
      coEvery { host.preview(personalUrl) } returns RssPreview.Ready(feed(listOf(second)))
      repeat(2) {
        val _ = rss.refresh(id)
      }
      assertEquals(finished, contentRepo.get(book))
      val source = rss.catalog(id)!!
      assertEquals(1, source.feed.episodes.count { it.url !in source.owners })
      val season = source.feed.stories(source.owners.keys).single { it.season == 2 }
      assertEquals(finished.currentChapter.value, season.episodes.single().url)
      val fourth =
        chapter.copy(url = "https://example.org/4", guid = "fourth", name = "Mia (S02F04)")
      coEvery { host.preview(personalUrl) } returns RssPreview.Ready(feed(listOf(second, fourth)))
      val _ = rss.refresh(id)
      assertEquals(2, contentRepo.get(book)!!.chapters.size)
      assertEquals(fourth.url, store.episodeUrl(contentRepo.get(book)!!.currentChapter.value))
    }

  @Test
  fun `saving both recordings of an episode keeps the season open for later episodes`() = runTest {
    val chapter = FreeBookChapter("https://example.org/3", "Mia (S02F03)", 1.hours, 42, "first")
    fun feed(vararg episodes: FreeBookChapter) =
      RssFeed(personalUrl, "Mia", null, null, episodes.toList(), serial = false)
    val book = addSeries(feed(chapter))
    val id = book.rssFeedId!!
    val second = chapter.copy(url = "https://example.org/new", guid = "second")
    coEvery { host.preview(personalUrl) } returns RssPreview.Ready(feed(second))
    val _ = rss.refresh(id)
    val source = rss.catalog(id)!!
    val recording = source.feed.episodes.single { it.url !in source.owners }
    val other = rss.save(source, RssChoice(listOf(recording))).single()
    val fourth = chapter.copy(url = "https://example.org/4", guid = "fourth", name = "Mia (S02F04)")
    coEvery { host.preview(personalUrl) } returns RssPreview.Ready(feed(second, fourth))
    assertEquals(RssChanges(1, 0, 0), rss.refresh(id))
    assertEquals(fourth.url, store.episodeUrl(contentRepo.get(book)!!.chapters.last().value))
    assertEquals(second.url, store.episodeUrl(contentRepo.get(other)!!.chapters.single().value))
    assertEquals(RssChanges(0, 0, 0), rss.refresh(id))
  }

  @Test
  fun `failing to add a season or replace a link keeps the saved source and follows`() = runTest {
    val id = addSeries(stories(4), season = 1).rssFeedId!!
    val source = rss.catalog(id)!!
    val previous = store.data.first()
    coEvery { chapterRepo.put(any<List<Chapter>>()) } throws
      android.database.sqlite.SQLiteFullException()
    val choice = RssChoice(source.feed.episodes, scope = RssFollow("Stories"), follow = true)
    assertTrue(rss.save(source, choice).isEmpty())
    assertEquals(previous, store.data.first())
    assertFalse(rss.replace(id, stories(6, "https://example.org/new?secret=two")))
    assertEquals(previous, store.data.first())
  }

  @Test
  fun `retrying after one book was saved recognizes a private episode at its new address`() =
    runTest {
      val feed = stories(2)
      val book = addSeries(feed)
      val id = book.rssFeedId!!
      val first = contentRepo.get(book)!!.currentChapter
      fun next(token: String): RssFeed {
        val chapters =
          stories(4, "https://example.org/stories?secret=$token").episodes.toMutableList()
        chapters[3] = chapters[3].copy(season = 3, url = chapters.first().url)
        chapters[0] = chapters.first().copy(url = url("archive"))
        return RssFeed(personalUrl, feed.title, null, null, chapters, serial = false)
      }
      coEvery { host.preview(personalUrl) } returnsMany
        listOf(RssPreview.Ready(next("one")), RssPreview.Ready(next("two")))
      failSecondWrite()
      assertEquals(null, rss.refresh(id))
      val added = contentRepo.all().single { it.metadata.part == "3" }
      assertEquals(url("archive"), store.episodeUrl(first.value))
      assertEquals(1, rss.catalog(id)!!.feed.episodes.count { it.season == 3 })
      assertEquals(RssChanges(1, 0, 0), rss.refresh(id))
      assertEquals(url("archive"), store.episodeUrl(first.value))
      assertEquals(added, contentRepo.get(added.id))
      assertEquals(next("two").episodes.last().url, store.episodeUrl(added.currentChapter.value))
    }

  @Test
  fun `a saved episode can move after a refresh omits its GUID`() = runTest {
    val feed = stories(1)
    val book = addSeries(feed, follow = false)
    val original = contentRepo.get(book)!!.currentChapter
    val episode = feed.episodes.single()
    val archive = episode.copy(url = url("archive"))
    coEvery { host.preview(personalUrl) } returnsMany
      listOf(
        RssPreview.Ready(personalFeed(episode.copy(guid = null))),
        RssPreview.Ready(personalFeed(archive)),
      )

    repeat(2) { checkNotNull(rss.refresh(book.rssFeedId!!)) }
    assertEquals(archive.url, store.episodeUrl(original.value))
  }

  @Test
  fun `a missing GUID does not make a shared GUID unique`() = runTest {
    val first = FreeBookChapter(url("one"), "River", 10.minutes, 42, "shared", season = 1)
    val second = first.copy(url = url("two"), name = "Forest", season = 2)
    val book = addSeries(personalFeed(first, second), season = 1)
    val saved = contentRepo.get(book)!!.currentChapter
    coEvery { host.preview(personalUrl) } returnsMany
      listOf(
        RssPreview.Ready(personalFeed(first, second.copy(guid = null))),
        RssPreview.Ready(personalFeed(second.copy(url = url("archive")))),
      )

    repeat(2) { checkNotNull(rss.refresh(book.rssFeedId!!)) }
    assertEquals(first.url, store.episodeUrl(saved.value))
  }

  @Test
  fun `a bookmark on an episode saved without a GUID survives a retry`() = runTest {
    val (first, second, third, fourth) = stories(4).episodes
    val earlier = third.copy(bonus = true)
    val book = addSeries(personalFeed(first, second, earlier))
    val id = book.rssFeedId!!
    val latest = third.copy(name = "Forest", guid = null)
    val archive = earlier.copy(url = url("archive"))
    coEvery { host.preview(personalUrl) } returnsMany
      listOf(
        RssPreview.Ready(personalFeed(first, second, latest, fourth)),
        RssPreview.Ready(
          personalFeed(first, second, archive, latest.copy(guid = "forest"), fourth),
        ),
      )
    failSecondWrite()

    assertNull(rss.refresh(id))
    fileChanges.bookmark = BookPosition(contentRepo.get(book)!!.chapters[1], 35_000)
    checkNotNull(rss.refresh(id))
    assertEquals(latest.url, store.episodeUrl(fileChanges.bookmark!!.chapterId.value))
  }

  private fun failSecondWrite() {
    var written = 0
    coEvery { chapterRepo.put(any<List<Chapter>>()) } answers
      {
        if (++written == 2) throw android.database.sqlite.SQLiteFullException()
        firstArg<List<Chapter>>().forEach { chapters[it.id] = it }
      }
  }

  private fun withoutEpisode3() = fullEpisodes(5).filter { it.number != 3 }.toTypedArray()

  // order: leaves the series a day old, so the next time the book opens Voice reads the feed
  private suspend fun addSeries(episodes: Int) {
    server.enqueue(MockResponse(body = feed(*fullEpisodes(episodes))))
    val wolf = catalog.series(FreeBookLanguage.English)!!.single()
    val _ = library.add(catalog.detail(wolf)!!)
    now += 25.hours
  }

  private suspend fun listenTo(
    episode: Int,
    position: Long,
    status: BookCategory = BookCategory.CURRENT,
  ) {
    contentRepo.put(
      contentRepo
        .get(id)!!
        .copy(
          currentChapter = ChapterId(url("$episode")),
          positionInChapter = position,
          status = status,
        ),
    )
  }
}
