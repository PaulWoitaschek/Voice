package voice.core.audiobookshelf.sync

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.spyk
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.MemoryBookRepository
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.bookId
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookPosition
import voice.core.data.CustomMetadata
import voice.core.data.ReadingProgress
import voice.core.data.repo.BookRepository
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LivePlaybackState
import voice.core.playback.LoadedBookProgress
import voice.core.playback.LoadedProgressResult
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerController
import voice.core.playback.RemotePosition
import voice.core.playback.RemoteProgressImpl
import voice.core.playback.playstate.PlayStateManager
import voice.core.store.Store

class ProgressSyncTest {

  private val server = MockWebServer()
  private lateinit var account: Account

  private val item =
    item(
      tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")),
      id = "item",
    )
  private val chapters by lazy { item.chapters(account)!! }
  private val bookId by lazy { account.bookId("item") }
  private val syncedProgress = Store<Map<String, SyncedProgress>>(emptyMap())
  private val playState =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val playStateManager = PlayStateManager(playState)
  private val coordinator = PlaybackCoordinator(playStateManager, mockk(relaxUnitFun = true))
  private val loadedProgress =
    mockk<LoadedBookProgress> {
      coEvery { applyIfLoaded(any()) } returns LoadedProgressResult.NotLoaded
    }

  @Before
  fun setUp() {
    server.start()
    account =
      Account(
        serverUrl = server.url("/").toString(),
        userId = "user",
        username = "paul",
        accessToken = "access",
        refreshToken = "refresh",
        libraryIds = listOf("library"),
        serverVersion = "2.37.1",
      )
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `the player saves a remote seek once and the next sync does not send it back`() = runTest {
    val book = book(positionMs = 0)
    val repo = spyk(MemoryBookRepository(book))
    val playedAt = Instant.fromEpochMilliseconds(10)
    coEvery {
      loadedProgress.applyIfLoaded(
        RemotePosition(
          book,
          ReadingProgress.InProgress(BookPosition(chapters[1].id, 20_000)),
          playedAt,
        ),
      )
    } coAnswers
      {
        repo.updateBook(bookId) {
          it.copy(
            currentChapter = chapters[1].id,
            positionInChapter = 20_000,
            status = BookCategory.CURRENT,
            lastPlayedAt = playedAt,
          )
        }
        LoadedProgressResult.Saved
      }
    val sync = progressSync(repo)
    val progress = listOf(serverProgress(currentTime = 80.0, lastUpdate = 10))

    sync.syncAll(account, progress)
    sync.syncAll(account, progress)

    assertEquals(80_000, repo.get(bookId)!!.position)
    assertEquals(playedAt, repo.get(bookId)!!.content.lastPlayedAt)
    assertEquals(80_000, syncedProgress.data.first()[bookId.value]!!.positionMs)
    coVerify(exactly = 1) { repo.updateBook(any(), any()) }
    coVerify(exactly = 0) { repo.updateBooks(match { it.isNotEmpty() }, any()) }
    coVerify(exactly = 1) {
      val _ = loadedProgress.applyIfLoaded(any())
    }
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `the first server position leaves the speed of the book alone`() = runTest {
    val book = book(positionMs = 0)
    val repo = MemoryBookRepository(book)

    progressSync(repo).syncAll(account, listOf(serverProgress(currentTime = 80.0, lastUpdate = 10)))

    val saved = repo.get(bookId)!!
    assertEquals(80_000L, saved.position)
    assertEquals(book.content.playbackSpeed, saved.content.playbackSpeed)
  }

  @Test
  fun `a rounded server position counts as synced without a jump or a new time`() = runTest {
    val book = book(positionMs = 30_500, lastPlayedAt = 5)
    val repo = MemoryBookRepository(book)
    val controller = player()

    progressSync(repo, controller)
      .syncAll(account, listOf(serverProgress(currentTime = 30.0, lastUpdate = 10)))

    assertEquals(book, repo.get(bookId))
    assertEquals(30_000, syncedProgress.data.first()[bookId.value]!!.positionMs)
    coVerify(exactly = 0) {
      val _ = loadedProgress.applyIfLoaded(any())
    }
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `progress played here is sent`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(0, finished = false, serverLastUpdate = 10))
    }
    server.enqueue(MockResponse(code = 200))

    progressSync(repo).syncAll(account, listOf(serverProgress(currentTime = 0.0, lastUpdate = 10)))

    val request = server.takeRequest(1, TimeUnit.SECONDS)!!
    assertEquals("PATCH", request.method)
    assertEquals("/api/me/progress/item", request.url.encodedPath)
    val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
    assertEquals(30.0, body.getValue("currentTime").jsonPrimitive.double)
    assertNull(body["isFinished"])
    assertEquals(30_000, syncedProgress.data.first()[bookId.value]!!.positionMs)
  }

  @Test
  fun `a book that plays sends the saved checkpoint and keeps it after a restart`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(0, finished = false, serverLastUpdate = 10))
    }
    server.enqueue(MockResponse(code = 200))

    val player = player()
    coEvery { player.savePositionForSync(bookId) } coAnswers
      {
        repo.updateBook(bookId) { it.copy(positionInChapter = 40_000) }
        true
      }
    progressSync(repo, player)
      .syncAll(account, listOf(serverProgress(currentTime = 0.0, lastUpdate = 10)))

    val body =
      Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
    assertEquals(40.0, body.getValue("currentTime").jsonPrimitive.double)
    assertEquals(40_000, syncedProgress.data.first()[bookId.value]!!.positionMs)
    server.enqueue(MockResponse(code = 200))
    progressSync(repo).syncAll(account, listOf(serverProgress(currentTime = 40.0, lastUpdate = 20)))
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `a pause waits for storage and stays confirmed after a restart`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    val player = player()
    val save = CompletableDeferred<Boolean>()
    coEvery { player.savePositionForSync(bookId) } coAnswers { save.await() }
    val sync = progressSync(repo, player)
    server.enqueue(MockResponse(code = 200))

    val report = async {
      sync.report(account, bookId) {
        assertEquals(37_000, it.position)
        true
      }
    }
    runCurrent()
    assertTrue(syncedProgress.data.first().isEmpty())
    repo.updateBook(bookId) { it.copy(positionInChapter = 37_000) }
    save.complete(true)
    report.await()
    assertEquals(37_000, syncedProgress.data.first().getValue(bookId.value).positionMs)

    val restarted = progressSync(repo)
    restarted.syncAll(account, listOf(serverProgress(currentTime = 37.0, lastUpdate = 10)))
    assertTrue(restarted.push(account, bookId))
    assertEquals(0, server.requestCount)
    repo.updateBook(bookId) { it.copy(positionInChapter = 30_000) }
    assertTrue(restarted.push(account, bookId))
    assertEquals(1, server.requestCount)
    assertEquals(30_000, syncedProgress.data.first().getValue(bookId.value).positionMs)
  }

  @Test
  fun `a failed pause report sends the final position until a new seek is saved`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    val player = player()
    coEvery { player.savePositionForSync(bookId) } coAnswers
      {
        repo.updateBook(bookId) { it.copy(positionInChapter = 37_000) }
        true
      } andThen
      true
    val sync = progressSync(repo, player)
    repeat(2) { server.enqueue(MockResponse(code = 200)) }

    sync.report(account, bookId) { false }
    assertEquals(37_000, syncedProgress.data.first().getValue(bookId.value).positionMs)

    repo.updateBook(bookId) { it.copy(positionInChapter = 45_000) }
    assertTrue(sync.push(account, bookId))
    assertEquals(45_000, syncedProgress.data.first().getValue(bookId.value).positionMs)
  }

  @Test
  fun `full sync retries a paused seek even when storage still matches the server`() =
    retryPausedSeek {
      it.syncAll(account, listOf(serverProgress(currentTime = 0.0, lastUpdate = 10)))
    }

  @Test
  fun `a queued upload retries a paused seek before comparing stored progress`() = retryPausedSeek {
    assertTrue(it.push(account, bookId))
  }

  private fun retryPausedSeek(sync: suspend (ProgressSync) -> Unit) = runTest {
    val book = book(positionMs = 0)
    val repo = MemoryBookRepository(book)
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(0, finished = false, serverLastUpdate = 10))
    }
    val player = pausedPlayer(book, 20_000)
    coEvery { player.savePositionForSync(bookId) } coAnswers
      {
        repo.updateBook(bookId) {
          it.copy(status = BookCategory.CURRENT, positionInChapter = 20_000)
        }
        true
      }
    server.enqueue(MockResponse(code = 200))
    sync(progressSync(repo, player))

    assertEquals(1, server.requestCount)
    val body =
      Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
    assertEquals(20.0, body.getValue("currentTime").jsonPrimitive.double)
    assertEquals(20_000, syncedProgress.data.first().getValue(bookId.value).positionMs)
    progressSync(repo).syncAll(account, listOf(serverProgress(currentTime = 20.0, lastUpdate = 20)))
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `a failed save prevents a stale report upload and confirmation`() = runTest {
    val book = book(positionMs = 30_000)
    val repo = MemoryBookRepository(book)
    val player = pausedPlayer(book, 20_000)
    coEvery { player.savePositionForSync(bookId) } returns false
    val sync = progressSync(repo, player)
    server.enqueue(MockResponse(code = 200))
    sync.report(account, bookId) { error("The position was not saved") }
    assertFalse(sync.push(account, bookId))
    sync.syncAll(account, listOf(serverProgress(currentTime = 30.0, lastUpdate = 10)))
    assertEquals(0, server.requestCount)
    assertTrue(syncedProgress.data.first().isEmpty())
  }

  @Test
  fun `a paused book sends its stored position`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(0, finished = false, serverLastUpdate = 10))
    }
    server.enqueue(MockResponse(code = 200))

    progressSync(repo).syncAll(account, listOf(serverProgress(currentTime = 0.0, lastUpdate = 10)))

    val body =
      Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
    assertEquals(30.0, body.getValue("currentTime").jsonPrimitive.double)
    assertEquals(30_000, syncedProgress.data.first()[bookId.value]!!.positionMs)
  }

  @Test
  fun `older confirmations distinguish a new book from a finish`() {
    val old =
      Json.decodeFromString<SyncedProgress>(
        """{"positionMs":0,"finished":false,"serverLastUpdate":5}""",
      )
    assertEquals(BookCategory.NOT_STARTED, old.status)
    assertEquals(BookCategory.FINISHED, old.copy(finished = true).status)
    assertEquals(BookCategory.CURRENT, old.copy(positionMs = 1).status)
  }

  @Test
  fun `after a rewind to zero Voice imports the first 1500 ms played on another device`() =
    runTest {
      val book = book(positionMs = 0, status = BookCategory.CURRENT, lastPlayedAt = 10)
      val repo = MemoryBookRepository(book)
      val sync = progressSync(repo, pausedPlayer(book, 0))
      server.enqueue(MockResponse(code = 200))
      sync.syncAll(account, listOf(serverProgress(currentTime = 10.0, lastUpdate = 5)))
      sync.syncAll(account, listOf(serverProgress(currentTime = 0.0, lastUpdate = 15)))
      assertTrue(syncedProgress.data.first().getValue(bookId.value).currentAtStart)

      val update = listOf(serverProgress(currentTime = 1.5, lastUpdate = 20))
      sync.syncAll(account, update)

      assertEquals(1_500L, repo.get(bookId)!!.position)
      assertEquals(SyncedProgress(1_500, false, 20), syncedProgress.data.first()[bookId.value])
      progressSync(repo).syncAll(account, update)
      assertEquals(1_500L, repo.get(bookId)!!.position)
      assertEquals(1, server.requestCount)
    }

  @Test
  fun `a local start at zero survives a server echo and a restart`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 0, status = BookCategory.CURRENT))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(0, finished = false, serverLastUpdate = 5))
    }
    server.enqueue(MockResponse(code = 200))

    assertTrue(progressSync(repo).push(account, bookId))
    val body =
      Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
    assertEquals(0.0, body.getValue("currentTime").jsonPrimitive.double)
    val restarted = progressSync(repo)
    restarted.syncAll(account, listOf(serverProgress(currentTime = 0.0, lastUpdate = 10)))
    assertTrue(restarted.push(account, bookId))

    assertEquals(BookCategory.CURRENT, repo.get(bookId)!!.content.status)
    assertEquals(BookCategory.CURRENT, syncedProgress.data.first().getValue(bookId.value).status)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `a manual finish sends the end and full progress even after a pause report`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000, status = BookCategory.FINISHED))
    val sync = progressSync(repo)
    server.enqueue(MockResponse(code = 200))

    sync.report(account, bookId) {
      assertEquals(120_000L, it.position)
      true
    }
    val body =
      Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
    assertEquals(120.0, body.getValue("currentTime").jsonPrimitive.double)
    assertEquals(1.0, body.getValue("progress").jsonPrimitive.double)
    assertEquals(true, body.getValue("isFinished").jsonPrimitive.boolean)
    sync.syncAll(
      account,
      listOf(serverProgress(currentTime = 30.0, lastUpdate = 10, isFinished = true)),
    )

    assertEquals(120_000L, repo.get(bookId)!!.position)
    assertEquals(BookCategory.FINISHED, repo.get(bookId)!!.content.status)
    assertEquals(120_000L, syncedProgress.data.first().getValue(bookId.value).positionMs)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `reopening at the time the server marked finished clears the finish before seeking`() =
    runTest {
      val repo = MemoryBookRepository(book(positionMs = 0))
      val sync = progressSync(repo)
      sync.syncAll(
        account,
        listOf(serverProgress(currentTime = 30.0, lastUpdate = 10, isFinished = true)),
      )
      repo.updateBook(bookId) {
        it.copy(
          status = BookCategory.CURRENT,
          currentChapter = chapters.first().id,
          positionInChapter = 30_000,
        )
      }
      server.enqueue(MockResponse(code = 200))

      assertTrue(sync.push(account, bookId))

      val request = server.takeRequest(1, TimeUnit.SECONDS)!!
      assertEquals("/api/me/progress/batch/update", request.url.encodedPath)
      val updates = Json.parseToJsonElement(request.body!!.utf8()).jsonArray
      assertEquals(2, updates.size)
      for (update in updates) {
        assertEquals("item", update.jsonObject.getValue("libraryItemId").jsonPrimitive.content)
      }
      assertEquals(0.0, updates.first().jsonObject.getValue("currentTime").jsonPrimitive.double)
      assertEquals(false, updates.first().jsonObject.getValue("isFinished").jsonPrimitive.boolean)
      assertEquals(30.0, updates.last().jsonObject.getValue("currentTime").jsonPrimitive.double)
      assertEquals(BookCategory.CURRENT, syncedProgress.data.first().getValue(bookId.value).status)
    }

  @Test
  fun `a session report near the end keeps the current status without repeating listening time`() =
    runTest {
      val repo = MemoryBookRepository(book(positionMs = 118_000))
      syncedProgress.updateData {
        mapOf(bookId.value to SyncedProgress(117_000, finished = false, serverLastUpdate = 10))
      }
      server.enqueue(MockResponse(code = 503))
      server.enqueue(MockResponse(code = 200))
      val sync = progressSync(repo)
      var reports = 0

      sync.report(account, bookId) {
        reports++
        true
      }

      assertEquals(1, reports)
      assertEquals(2, server.requestCount)
      val first = server.takeRequest(1, TimeUnit.SECONDS)!!
      val request = server.takeRequest(1, TimeUnit.SECONDS)!!
      assertEquals("/api/me/progress/batch/update", first.url.encodedPath)
      assertEquals(first.url, request.url)
      assertEquals(first.body, request.body)
      val restore = Json.parseToJsonElement(request.body!!.utf8()).jsonArray.last().jsonObject
      assertEquals(118.0, restore.getValue("currentTime").jsonPrimitive.double)
      assertEquals(0.0, restore.getValue("markAsFinishedTimeRemaining").jsonPrimitive.double)
      assertEquals(118_000L, syncedProgress.data.first().getValue(bookId.value).positionMs)
      assertEquals(BookCategory.CURRENT, syncedProgress.data.first().getValue(bookId.value).status)
    }

  @Test
  fun `a full sync retries two failed corrections without importing the automatic finish`() =
    runTest {
      val repo = MemoryBookRepository(book(positionMs = 118_000))
      syncedProgress.updateData {
        mapOf(bookId.value to SyncedProgress(117_000, finished = false, serverLastUpdate = 10))
      }
      val sync = progressSync(repo)
      repeat(2) { server.enqueue(MockResponse(code = 503)) }
      server.enqueue(MockResponse(code = 200))

      sync.report(account, bookId) { true }
      assertEquals(2, server.requestCount)
      progressSync(repo)
        .syncAll(
          account,
          listOf(serverProgress(currentTime = 118.0, lastUpdate = 20, isFinished = true)),
        )

      assertEquals(BookCategory.CURRENT, repo.get(bookId)!!.content.status)
      assertEquals(118_000L, repo.get(bookId)!!.position)
      repeat(3) {
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/api/me/progress/batch/update", request.url.encodedPath)
      }
      assertEquals(BookCategory.CURRENT, syncedProgress.data.first().getValue(bookId.value).status)
    }

  @Test
  fun `a seek into the final seconds leaves the book in progress`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 118_000))
    server.enqueue(MockResponse(code = 200))

    assertTrue(progressSync(repo).push(account, bookId))

    val request = server.takeRequest(1, TimeUnit.SECONDS)!!
    val body = Json.parseToJsonElement(request.body!!.utf8()).jsonArray.last().jsonObject
    assertNull(body["isFinished"])
    assertEquals(0.0, body.getValue("markAsFinishedTimeRemaining").jsonPrimitive.double)
    assertEquals(BookCategory.CURRENT, syncedProgress.data.first().getValue(bookId.value).status)
  }

  @Test
  fun `a newer local reset wins without a previous confirmation`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 0, lastPlayedAt = 20))
    server.enqueue(MockResponse(code = 200))

    progressSync(repo).syncAll(account, listOf(serverProgress(currentTime = 80.0, lastUpdate = 10)))

    assertEquals(BookCategory.NOT_STARTED, repo.get(bookId)!!.content.status)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `a finished book marked as not started starts over on the server too`() = runTest {
    // format: the server keeps a finished book finished when only its time is sent and the time
    // didn't change
    val repo = MemoryBookRepository(book(positionMs = 0))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(120_000, finished = true, serverLastUpdate = 10))
    }
    server.enqueue(MockResponse(code = 200))

    progressSync(repo)
      .syncAll(
        account,
        listOf(serverProgress(currentTime = 0.0, lastUpdate = 10, isFinished = true)),
      )

    val body =
      Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
    assertEquals(false, body.getValue("isFinished").jsonPrimitive.boolean)
  }

  @Test
  fun `an older confirmation in the last seconds moves to the end without an upload`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 112_000, status = BookCategory.FINISHED))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(112_000, finished = true, serverLastUpdate = 10))
    }

    val sync = progressSync(repo)
    server.enqueue(MockResponse(code = 200))
    assertTrue(sync.push(account, bookId))
    sync.syncAll(
      account,
      listOf(serverProgress(currentTime = 112.0, lastUpdate = 10, isFinished = true)),
    )
    assertEquals(120_000L, syncedProgress.data.first().getValue(bookId.value).positionMs)
    sync.syncAll(
      account,
      listOf(serverProgress(currentTime = 0.0, lastUpdate = 20, isFinished = true)),
    )

    assertEquals(SyncedProgress(120_000, true, 20), syncedProgress.data.first()[bookId.value])
    assertEquals(120_000, repo.get(bookId)!!.position)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `a book finished on another device moves to its end`() = runTest {
    val book = book(positionMs = 30_000)
    val repo = MemoryBookRepository(book)
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(30_000, finished = false, serverLastUpdate = 10))
    }

    val sync = progressSync(repo)
    sync.syncAll(
      account,
      listOf(serverProgress(currentTime = 50.0, lastUpdate = 20, isFinished = true)),
    )
    coVerify(exactly = 1) {
      val _ =
        loadedProgress.applyIfLoaded(
          RemotePosition(book, ReadingProgress.Finished, Instant.fromEpochMilliseconds(20)),
        )
    }

    assertEquals(120_000, repo.get(bookId)!!.position)
    assertEquals(BookCategory.FINISHED, repo.get(bookId)!!.content.status)
    assertEquals(SyncedProgress(120_000, true, 20), syncedProgress.data.first()[bookId.value])
    assertTrue(sync.push(account, bookId))
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `a finish from a longer edition uses the end of the current files`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 0))
    val progress =
      serverProgress(currentTime = 180.0, duration = 180.0, lastUpdate = 20, isFinished = true)

    progressSync(repo).syncAll(account, listOf(progress))

    assertEquals(120_000L, repo.get(bookId)!!.position)
    assertEquals(SyncedProgress(120_000, true, 20), syncedProgress.data.first()[bookId.value])
  }

  @Test
  fun `a remote reopen restores the reported position after a finish`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    val sync = progressSync(repo)
    sync.syncAll(
      account,
      listOf(serverProgress(currentTime = 30.0, lastUpdate = 10, isFinished = true)),
    )
    assertEquals(BookCategory.FINISHED, repo.get(bookId)!!.content.status)
    assertEquals(120_000L, repo.get(bookId)!!.position)

    sync.syncAll(account, listOf(serverProgress(currentTime = 30.0, lastUpdate = 20)))
    assertEquals(BookCategory.CURRENT, repo.get(bookId)!!.content.status)
    assertEquals(30_000L, repo.get(bookId)!!.position)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `when both sides moved, the newer position wins`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000, lastPlayedAt = 5_000))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(0, finished = false, serverLastUpdate = 1))
    }

    progressSync(repo)
      .syncAll(account, listOf(serverProgress(currentTime = 90.0, lastUpdate = 9_000)))

    assertEquals(90_000, repo.get(bookId)!!.position)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `what Voice sent itself doesn't count as a change on the server`() = runTest {
    val repo =
      MemoryBookRepository(
        book(positionMs = 120_000, lastPlayedAt = 1, status = BookCategory.FINISHED),
      )
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(30_000, finished = false, serverLastUpdate = 10))
    }
    server.enqueue(MockResponse(code = 200))

    progressSync(repo).syncAll(account, listOf(serverProgress(currentTime = 30.0, lastUpdate = 20)))

    assertEquals(120_000, repo.get(bookId)!!.position)
    val body =
      Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
    assertEquals(true, body.getValue("isFinished").jsonPrimitive.boolean)
  }

  @Test
  fun `a position that couldn't be sent goes up with the next sync`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    val sync = progressSync(repo)
    server.enqueue(MockResponse(code = 500))
    server.enqueue(MockResponse(code = 200))

    assertEquals(false, sync.push(account, bookId))
    assertNull(syncedProgress.data.first()[bookId.value])

    assertEquals(true, sync.push(account, bookId))
    assertEquals(2, server.requestCount)
    assertEquals(30_000, syncedProgress.data.first()[bookId.value]!!.positionMs)
  }

  @Test
  fun `a position that didn't move isn't sent again`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(30_500, finished = false, serverLastUpdate = 10))
    }

    assertEquals(true, progressSync(repo).push(account, bookId))
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `the places of 1,000 books from another app are taken over in one write`() = runTest {
    val books = List(1_000) { book(positionMs = 0, itemId = "item$it") }
    val repo = spyk(MemoryBookRepository(*books.toTypedArray()))
    val progress =
      List(1_000) {
        serverProgress(currentTime = 80.0, lastUpdate = 10, itemId = "item$it")
      }

    progressSync(repo).syncAll(account, progress)

    assertTrue(repo.all().all { it.position == 80_000L })
    assertEquals(1_000, syncedProgress.data.first().size)
    coVerify(exactly = 1) { repo.updateBooks(any(), any()) }
    coVerify(exactly = 0) { repo.updateBook(any(), any()) }
  }

  @Test
  fun `a position the player rejects is neither saved nor marked as synced`() = runTest {
    assertEquals(0, syncRemotePosition { LoadedProgressResult.Rejected }.position)
    assertNull(syncedProgress.data.first()[bookId.value])
  }

  @Test
  fun `a book missing from the batch write gets its position on the next sync`() = runTest {
    val book = book(positionMs = 0)
    val repo = spyk(MemoryBookRepository(book))
    coEvery { repo.updateBooks(any(), any()) } returns Unit andThenAnswer { callOriginal() }
    val sync = progressSync(repo)
    val progress = listOf(serverProgress(currentTime = 80.0, lastUpdate = 10))

    sync.syncAll(account, progress)

    assertNull(syncedProgress.data.first()[bookId.value])
    assertEquals(book, repo.get(bookId))

    sync.syncAll(account, progress)

    assertEquals(80_000, repo.get(bookId)!!.position)
    assertEquals(80_000, syncedProgress.data.first()[bookId.value]!!.positionMs)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `a loaded book keeps playing when playback starts during sync`() = runTest {
    val stored = syncRemotePosition {
      playState.value = PlayStateManager.PlayState.Playing(bookId)
      LoadedProgressResult.NotLoaded
    }

    assertEquals(0, stored.position)
    assertNull(syncedProgress.data.first()[bookId.value])
  }

  @Test
  fun `a book that starts while syncing the next book keeps its place in the batch`() = runTest {
    val first = book(positionMs = 0)
    val second = book(positionMs = 0, itemId = "other")
    val repo = spyk(MemoryBookRepository(first, second))
    coEvery { loadedProgress.applyIfLoaded(match { it.book == second }) } coAnswers
      {
        playState.value = PlayStateManager.PlayState.Playing(first.id)
        LoadedProgressResult.NotLoaded
      }

    progressSync(repo)
      .syncAll(
        account,
        listOf(
          serverProgress(currentTime = 80.0, lastUpdate = 10),
          serverProgress(currentTime = 80.0, lastUpdate = 10, itemId = "other"),
        ),
      )

    assertEquals(0, repo.get(first.id)!!.position)
    assertEquals(80_000, repo.get(second.id)!!.position)
    assertEquals(setOf(second.id.value), syncedProgress.data.first().keys)
    coVerify(exactly = 1) { repo.updateBooks(any(), any()) }
  }

  @Test
  fun `a loaded book keeps a seek during sync`() = runTest {
    val stored = syncRemotePosition { repo ->
      repo.updateBook(bookId) { it.copy(status = BookCategory.CURRENT, positionInChapter = 25_000) }
      LoadedProgressResult.NotLoaded
    }

    assertEquals(25_000, stored.position)
    assertNull(syncedProgress.data.first()[bookId.value])
  }

  @Test
  fun `a play at the same place during the sync keeps its place`() = runTest {
    val stored = syncRemotePosition { repo ->
      repo.updateBook(bookId) { it.copy(lastPlayedAt = Instant.fromEpochMilliseconds(5)) }
      LoadedProgressResult.NotLoaded
    }

    assertEquals(0, stored.position)
    assertNull(syncedProgress.data.first()[bookId.value])
  }

  private suspend fun syncRemotePosition(
    apply: suspend (BookRepository) -> LoadedProgressResult,
  ): Book {
    val book = book(positionMs = 0)
    val repo = MemoryBookRepository(book)
    coEvery {
      loadedProgress.applyIfLoaded(
        RemotePosition(
          book,
          ReadingProgress.InProgress(BookPosition(chapters[1].id, 20_000)),
          Instant.fromEpochMilliseconds(10),
        ),
      )
    } coAnswers { apply(repo) }
    progressSync(repo).syncAll(account, listOf(serverProgress(currentTime = 80.0, lastUpdate = 10)))
    return repo.get(bookId)!!
  }

  @Test
  fun `a book that is about to play gets the position of another device`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 10_000))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(10_000, finished = false, serverLastUpdate = 10))
    }
    server.enqueue(
      MockResponse(
        code = 200,
        body = """{"libraryItemId":"item","duration":120,"currentTime":80,"lastUpdate":20}""",
      ),
    )

    progressSync(repo).pull(account, bookId)

    assertEquals("/api/me/progress/item", server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath)
    assertEquals(80_000, repo.get(bookId)!!.position)
    assertEquals(80_000, syncedProgress.data.first()[bookId.value]!!.positionMs)
  }

  @Test
  fun `a book that is about to play keeps its place when the server has none`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 10_000))
    server.enqueue(MockResponse(code = 404))

    progressSync(repo).pull(account, bookId)

    assertEquals(10_000, repo.get(bookId)!!.position)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `a book that is about to play keeps its place when the server is away`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 10_000))
    server.close()

    progressSync(repo).pull(account, bookId)

    assertEquals(10_000, repo.get(bookId)!!.position)
  }

  @Test
  fun `a book that is about to play keeps its place when the server answers with a page`() =
    runTest {
      val repo = MemoryBookRepository(book(positionMs = 10_000))
      server.enqueue(MockResponse(code = 200, body = "<html></html>"))

      progressSync(repo).pull(account, bookId)

      assertEquals(10_000, repo.get(bookId)!!.position)
    }

  @Test
  fun `the place of another device is taken over before the library`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 0))
    val progress = listOf(serverProgress(currentTime = 80.0, lastUpdate = 10))

    progressSync(repo).syncAll(account, progress, beforeLibrary = true)

    assertEquals(80_000, repo.get(bookId)!!.position)
  }

  @Test
  fun `a book that plays keeps its place`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 0))
    playState.value = PlayStateManager.PlayState.Playing(bookId)
    val progress = listOf(serverProgress(currentTime = 80.0, lastUpdate = 10))

    progressSync(repo).syncAll(account, progress, beforeLibrary = true)

    assertEquals(0, repo.get(bookId)!!.position)
  }

  @Test
  fun `a book with another length on the server waits for the library`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 30_000))
    syncedProgress.updateData {
      mapOf(bookId.value to SyncedProgress(30_000, finished = false, serverLastUpdate = 5))
    }
    val progress = listOf(serverProgress(currentTime = 80.0, lastUpdate = 10, duration = 180.0))

    progressSync(repo).syncAll(account, progress, beforeLibrary = true)

    assertEquals(30_000, repo.get(bookId)!!.position)
    assertEquals(5, syncedProgress.data.first()[bookId.value]!!.serverLastUpdate)
  }

  @Test
  fun `a quick pull waits for the files of a longer book`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 0))
    val sync = progressSync(repo)
    server.enqueue(MockResponse(body = """{"currentTime":160,"duration":180,"lastUpdate":10}"""))
    server.enqueue(MockResponse(code = 200))
    val progress = serverProgress(currentTime = 160.0, lastUpdate = 10, duration = 180.0)

    sync.pull(account, bookId)
    sync.syncAll(account, listOf(progress))

    assertEquals(0, repo.get(bookId)!!.position)
    assertNull(syncedProgress.data.first()[bookId.value])

    val longer =
      book(positionMs = 0).let { old ->
        old.copy(chapters = old.chapters.map { it.copy(duration = 90_000) })
      }
    val updated = MemoryBookRepository(longer)
    progressSync(updated).syncAll(account, listOf(progress))

    assertEquals(160_000, updated.get(bookId)!!.position)
    assertEquals(160_000, syncedProgress.data.first().getValue(bookId.value).positionMs)
  }

  @Test
  fun `a pending replacement neither imports nor sends a position while other books sync`() =
    runTest {
      val waiting = book(positionMs = 30_000)
      val other = book(positionMs = 0, itemId = "other")
      val repo = MemoryBookRepository(waiting, other)
      val sync = progressSync(repo)
      server.enqueue(MockResponse(code = 200))
      val progress =
        listOf(
          serverProgress(currentTime = 80.0, lastUpdate = 10, duration = 180.0),
          serverProgress(currentTime = 50.0, lastUpdate = 20, itemId = "other"),
        )

      sync.syncAll(account, progress, sync.beginRead(), pendingFiles = setOf(waiting.id))
      sync.syncAll(account, progress.drop(1), sync.beginRead(), pendingFiles = setOf(waiting.id))

      assertEquals(30_000L, repo.get(waiting.id)!!.position)
      assertNull(syncedProgress.data.first()[waiting.id.value])
      assertEquals(50_000L, repo.get(other.id)!!.position)
      assertEquals(0, server.requestCount)
    }

  @Test
  fun `a book with another length on the server gets its place after the library`() = runTest {
    val repo = MemoryBookRepository(book(positionMs = 0))
    val progress = listOf(serverProgress(currentTime = 80.0, lastUpdate = 10, duration = 180.0))

    progressSync(repo).syncAll(account, progress)

    assertEquals(80_000, repo.get(bookId)!!.position)
  }

  private suspend fun ProgressSync.syncAll(
    account: Account,
    serverProgress: List<AbsMediaProgress>,
    beforeLibrary: Boolean = false,
  ) = syncAll(account, serverProgress, beginRead(), beforeLibrary, pendingFiles = emptySet())

  private fun pausedPlayer(book: Book, time: Long): PlayerController {
    val player = player()
    coEvery { player.livePlaybackState() } returns
      LivePlaybackState(
        book.id,
        book.currentChapter.id,
        time,
        isPlaying = false,
        playbackSpeed = 1F,
      )
    return player
  }

  private fun player(): PlayerController = mockk {
    coEvery { livePlaybackState() } returns null
    coEvery { savePositionForSync(any()) } returns true
  }

  private fun progressSync(
    repo: BookRepository,
    playerController: PlayerController = player(),
  ): ProgressSync {
    val accountStore = AccountStore(Store(account))
    return ProgressSync(
      http = AudiobookshelfHttp(accountStore, OkHttpClient()),
      accountStore = accountStore,
      bookRepository = repo,
      syncedProgressStore = SyncedProgressStore(syncedProgress),
      playStateManager = playStateManager,
      playerController = playerController,
      remoteProgress =
        RemoteProgressImpl(
          repo,
          coordinator,
          loadedProgress,
          LastPlaybackSpeedStore(Store(1.75F)),
          mockk(relaxUnitFun = true),
        ),
    )
  }

  private fun book(
    positionMs: Long,
    lastPlayedAt: Long = 0,
    itemId: String = "item",
    status: BookCategory = if (positionMs == 0L) BookCategory.NOT_STARTED else BookCategory.CURRENT,
  ): Book {
    val serverItem = item.copy(id = itemId)
    val chapters = serverItem.chapters(account)!!
    val content =
      serverItem
        .toBookContent(account, chapters, existing = null)
        .copy(lastPlayedAt = Instant.fromEpochMilliseconds(lastPlayedAt))
    return Book(content, chapters, CustomMetadata(content.id)).let { book ->
      val position = book.positionAt(positionMs)
      book.update {
        it.copy(
          currentChapter = position.chapterId,
          positionInChapter = position.positionInChapter,
          status = status,
        )
      }
    }
  }

  private fun serverProgress(
    currentTime: Double,
    lastUpdate: Long,
    isFinished: Boolean = false,
    itemId: String = "item",
    duration: Double = 120.0,
  ) =
    AbsMediaProgress(
      libraryItemId = itemId,
      duration = duration,
      currentTime = currentTime,
      isFinished = isFinished,
      lastUpdate = lastUpdate,
    )
}
