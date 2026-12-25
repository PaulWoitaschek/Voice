package voice.core.audiobookshelf.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.runner.RunWith
import retrofit2.HttpException
import retrofit2.Response
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.Preferences
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.account.SyncedBookmarksStore
import voice.core.audiobookshelf.api.AbsBookmark
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AbsUser
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.api.BatchGetResponse
import voice.core.audiobookshelf.api.LibraryItemsResponse
import voice.core.audiobookshelf.api.ListeningSessionsResponse
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.bookId
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.freeBook
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.serverBook
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.Bookmark
import voice.core.data.ServerListeningSession
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.BookmarkRepo
import voice.core.data.repo.ChapterRepo
import voice.core.data.repo.ListeningStatsRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult
import voice.core.playback.PlayerController
import voice.core.playback.playstate.PlayStateManager

@RunWith(AndroidJUnit4::class)
class AudiobookshelfSyncTest {

  private val account =
    Account(
      serverUrl = "https://abs.example.com/",
      userId = "user",
      username = "paul",
      accessToken = "access",
      refreshToken = "refresh",
      libraryIds = listOf("library"),
      serverVersion = "2.37.1",
    )
  private val firstProgress = listOf(AbsMediaProgress(libraryItemId = "item", currentTime = 80.0))
  private val secondProgress = listOf(AbsMediaProgress(libraryItemId = "item", currentTime = 90.0))
  private val bookmarks = listOf(AbsBookmark(libraryItemId = "item", time = 5.0))

  private val api =
    mockk<AudiobookshelfApi> {
      coEvery { listeningSessions(any(), any()) } returns ListeningSessionsResponse(emptyList(), 0)
      coEvery { me() } returnsMany
        listOf(
          AbsUser(id = "user", username = "paul", mediaProgress = firstProgress),
          AbsUser(
            id = "user",
            username = "paul",
            mediaProgress = secondProgress,
            bookmarks = bookmarks,
          ),
        )
    }
  private val librarySync = mockk<LibrarySync>(relaxUnitFun = true)
  private val state =
    MutableStateFlow<PlayStateManager.PlayState>(PlayStateManager.PlayState.Paused)
  private val progressSync =
    mockk<ProgressSync>(relaxUnitFun = true) {
      every { beginRead() } returns 0L
    }
  private val bookmarkSync = mockk<BookmarkSync>(relaxUnitFun = true)

  private val stats = mockk<ListeningStatsRepo>(relaxUnitFun = true)
  private val preferences = PreferencesStore(MemoryDataStore(Preferences(deviceId = "phone")))
  private val context = mockk<Context>()
  private val accountStore = AccountStore(MemoryDataStore<Account?>(account))
  private val books =
    mockk<BookRepository>(relaxUnitFun = true) {
      coEvery { all() } returns emptyList()
      every { flow() } returns flowOf(emptyList())
    }
  private val current = CurrentBookStore(MemoryDataStore<BookId?>(null)) { true }
  private val contents = mockk<BookContentRepo> { coEvery { all() } returns emptyList() }
  private val player = mockk<PlayerController>(relaxUnitFun = true)
  private val downloads = mockk<AudiobookshelfDownloads>(relaxUnitFun = true)
  private val sync = createSync(bookmarkSync)

  private fun createSync(bookmarkSync: BookmarkSync, librarySync: LibrarySync = this.librarySync) =
    AudiobookshelfSync(
      accountStore = accountStore,
      http = mockk<AudiobookshelfHttp> { every { authenticatedApi(any()) } returns api },
      librarySync = librarySync,
      progressSync = progressSync,
      bookmarkSync = bookmarkSync,
      downloads = downloads,
      playerController = player,
      listeningSessionReporter = mockk(relaxUnitFun = true),
      listeningSessionSync = ListeningSessionSync(preferences, stats),
      bookRepository = books,
      contentRepo = contents,
      currentBookStore = current,
      playStateManager = PlayStateManager(state),
      context = context,
    )

  @Test
  fun `opening a book updates marks in place and only replaces changed downloads`() = runBlocking {
    val book = serverBook("item", account)
    coEvery { librarySync.refreshBook(account, book.id, any()) } returnsMany
      listOf(BookChange.Marks, BookChange.Files, null)
    repeat(3) { sync.refreshBook(book.id).join() }
    verify(exactly = 1) { player.refreshSeries(book.id) }
    coVerify(exactly = 1) { downloads.reconcile(book.id) }
    coVerify(exactly = 0) { downloads.reconcile() }
  }

  @Test
  fun `a deferred refresh retries the open book after pause`() = runBlocking {
    val id = serverBook("item", account).id
    val retried = CompletableDeferred<Set<BookId>>()
    state.value = PlayStateManager.PlayState.Playing(id)
    coEvery { librarySync.refreshBook(account, id, any()) } answers
      {
        thirdArg<MutableMap<BookId, FileChangeResult>>()[id] = FileChangeResult.Deferred
        null
      }
    coEvery { librarySync.sync(account, any(), any()) } answers
      {
        val _ = retried.complete(thirdArg())
      }
    try {
      sync.refreshBook(id).join()
      assertFalse(retried.isCompleted)
      state.value = PlayStateManager.PlayState.Paused
      assertEquals(setOf(id), withTimeout(5_000) { retried.await() })
    } finally {
      sync.cancel()
    }
  }

  @Test
  fun `opening a book retries a failed replacement before allowing progress sync`() = runBlocking {
    val id = serverBook("item", account).id
    val retried = CompletableDeferred<Set<BookId>>()
    coEvery { librarySync.refreshBook(account, id, any()) } answers
      {
        thirdArg<MutableMap<BookId, FileChangeResult>>()[id] = FileChangeResult.Rejected
        null
      }
    coEvery { librarySync.sync(account, any(), any()) } answers
      {
        val _ = retried.complete(thirdArg())
      }
    try {
      sync.refreshBook(id).join()
      sync.refreshProgress(id)
      coVerify(exactly = 0) { progressSync.pull(account, id) }
      sync.refreshBook(id).join()
      assertEquals(setOf(id), withTimeout(5_000) { retried.await() })
    } finally {
      sync.cancel()
    }
  }

  @Test
  fun `opening a server book without a login skips the request`() = runTest {
    val _ = accountStore.updateData { account.copy(needsLogin = true) }
    sync.refreshBook(serverBook("item", account).id).join()
    coVerify(exactly = 0) {
      val _ = librarySync.refreshBook(any(), any(), any())
    }
  }

  @Test
  fun `signing out cancels the open book request`() = runBlocking {
    val started = CompletableDeferred<Unit>()
    coEvery { librarySync.refreshBook(any(), any(), any()) } coAnswers
      {
        started.complete(Unit)
        awaitCancellation()
      }
    val request = sync.refreshBook(serverBook("item", account).id)
    withTimeout(5_000) { started.await() }
    sync.cancel()
    assertTrue(request.isCancelled)
    verify(exactly = 0) { player.refreshSeries(any()) }
  }

  @Test
  fun `logout clears a selection missing from the catalog`() = runTest {
    current.selectPlaying(serverBook().id)

    sync.hideOtherAccounts(null)

    assertEquals(null, current.data.first())
  }

  @Test
  fun `logout preserves a book selected while the server books disappear`() = runTest {
    val server = serverBook()
    val other = freeBook()
    coEvery { contents.all() } returns listOf(server.content)
    current.selectPlaying(server.id)
    coEvery { books.updateBooks(setOf(server.id), any()) } coAnswers
      {
        current.selectPlaying(other.id)
      }

    sync.hideOtherAccounts(null)

    assertEquals(other.id, current.data.first())
  }

  private fun TestScope.observe(vararg initial: Book): MutableStateFlow<List<Book>> {
    val library = MutableStateFlow(initial.toList())
    every { books.flow() } returns library
    coEvery { progressSync.push(account, any()) } returns true
    backgroundScope.launch { sync.pushLocalChanges() }
    runCurrent()
    return library
  }

  private fun Book.at(position: Long) = update {
    it.copy(positionInChapter = position, status = BookCategory.CURRENT)
  }

  @Test
  fun `a status change sends progress without moving the position`() = runTest {
    val book = serverBook("item", account)
    val library = observe(book)
    library.value = listOf(book.at(0))
    advanceTimeBy(4_000)
    library.value = listOf(book.update { it.copy(status = BookCategory.FINISHED) })
    advanceTimeBy(4_000)

    coVerify(exactly = 2) {
      val _ = progressSync.push(account, book.id)
    }
  }

  @Test
  fun `a seek right after startup goes up once and stored places wait for the full sync`() =
    runTest {
      val first = serverBook("first", account).at(5_000)
      val second = serverBook("second", account).at(8_000)
      val library = observe(first, second)
      library.value = listOf(first.at(9_000), second)
      advanceTimeBy(1_000)
      library.value = listOf(first.at(11_000), second, serverBook("third", account).at(4_000))
      advanceTimeBy(4_000)

      coVerify(exactly = 1) {
        val _ = progressSync.push(account, first.id)
      }
      coVerify(exactly = 1) {
        val _ = progressSync.push(any(), any())
      }
    }

  @Test
  fun `a book that leaves and returns starts with a fresh position`() = runTest {
    val book = serverBook("item", account)
    val library = observe(book)
    library.value = listOf(book.at(5_000))
    advanceTimeBy(1_000)
    library.value = emptyList()
    runCurrent()
    library.value = listOf(book.at(9_000))
    advanceTimeBy(4_000)

    coVerify(exactly = 0) {
      val _ = progressSync.push(any(), any())
    }
  }

  @Test
  fun `a late failure cannot retry the stored position of a book that returns`() = runTest {
    val first = serverBook("first", account)
    val second = serverBook("second", account)
    val library = observe(first, second)
    val reply = CompletableDeferred<Boolean>()
    coEvery { progressSync.push(account, first.id) } coAnswers
      {
        withContext(NonCancellable) { reply.await() }
      }
    library.value = listOf(first.at(5_000), second)
    advanceTimeBy(4_000)
    library.value = listOf(second)
    runCurrent()
    reply.complete(false)
    runCurrent()
    library.value = listOf(first.at(9_000), second)
    runCurrent()
    library.value = listOf(first.at(9_000), second.at(7_000))
    advanceTimeBy(4_000)

    coVerify(exactly = 1) {
      val _ = progressSync.push(account, first.id)
    }
    coVerify(exactly = 1) {
      val _ = progressSync.push(account, second.id)
    }
  }

  @Test
  fun `a slow push holds up only the next seek in the same book`() = runTest {
    val first = serverBook("first", account)
    val second = serverBook("second", account)
    val library = observe(first, second)
    val reply = CompletableDeferred<Boolean>()
    coEvery { progressSync.push(account, first.id) } coAnswers { reply.await() }
    advanceTimeBy(4_000)
    library.value = listOf(first.at(5_000), second)
    advanceTimeBy(4_000)
    library.value = listOf(first.at(9_000), second.at(7_000))
    advanceTimeBy(4_000)

    coVerify(exactly = 1) {
      val _ = progressSync.push(account, first.id)
    }
    coVerify(exactly = 1) {
      val _ = progressSync.push(account, second.id)
    }
    reply.complete(true)
    advanceTimeBy(4_000)
    coVerify(exactly = 2) {
      val _ = progressSync.push(account, first.id)
    }
  }

  @Test
  fun `one failed push leaves other books free and retries on the next change`() = runTest {
    val first = serverBook("first", account)
    val second = serverBook("second", account)
    val library = observe(first, second)
    coEvery { progressSync.push(account, first.id) } returnsMany listOf(false, true)
    advanceTimeBy(4_000)
    library.value = listOf(first.at(5_000), second.at(7_000))
    advanceTimeBy(4_000)
    coVerify(exactly = 1) {
      val _ = progressSync.push(account, second.id)
    }

    library.value = listOf(first.at(5_000), second.at(9_000))
    advanceTimeBy(4_000)
    coVerify(exactly = 2) {
      val _ = progressSync.push(account, first.id)
    }
    coVerify(exactly = 2) {
      val _ = progressSync.push(account, second.id)
    }
  }

  @Test
  fun `a failed save after a push allows a retry and later pushes for other books`() = runTest {
    val first = serverBook("first", account)
    val second = serverBook("second", account)
    val library = observe(first, second)
    coEvery { progressSync.push(account, first.id) } throws IOException() andThen true
    library.value = listOf(first.at(5_000), second)
    advanceTimeBy(4_000)
    library.value = listOf(first.at(5_000), second.at(7_000))
    advanceTimeBy(4_000)

    coVerify(exactly = 1) {
      val _ = progressSync.push(account, second.id)
    }
    coVerify(exactly = 2) {
      val _ = progressSync.push(account, first.id)
    }
  }

  @Test
  fun `playback and pending files leave a seek in another book free`() = runTest {
    val playing = serverBook("playing", account)
    val waiting = serverBook("waiting", account)
    val other = serverBook("other", account)
    coEvery { librarySync.sync(account, any(), any()) } answers
      {
        secondArg<MutableMap<BookId, FileChangeResult>>()[waiting.id] = FileChangeResult.Rejected
      }
    sync.syncNow(account)
    state.value = PlayStateManager.PlayState.Playing(playing.id)
    val library = observe(playing, waiting, other)
    advanceTimeBy(4_000)
    for (second in 1..5) {
      library.value = listOf(playing.at(second * 1_000L), waiting.at(5_000), other.at(8_000))
      advanceTimeBy(1_000)
    }

    coVerify(exactly = 1) {
      val _ = progressSync.push(account, other.id)
    }
    advanceTimeBy(4_000)
    coVerify(exactly = 1) {
      val _ = progressSync.push(any(), any())
    }
  }

  @Test
  fun `signing out cancels running and queued pushes`() = runTest {
    val first = serverBook("first", account)
    val second = serverBook("second", account)
    val library = observe(first, second)
    val cancelled = CompletableDeferred<Unit>()
    coEvery { progressSync.push(account, first.id) } coAnswers
      {
        try {
          awaitCancellation()
        } finally {
          cancelled.complete(Unit)
        }
      }
    advanceTimeBy(4_000)
    library.value = listOf(first.at(5_000), second)
    advanceTimeBy(4_000)
    library.value = listOf(first.at(5_000), second.at(7_000))
    runCurrent()
    accountStore.updateData { null }
    advanceTimeBy(4_000)

    assertTrue(cancelled.isCompleted)
    coVerify(exactly = 0) {
      val _ = progressSync.push(account, second.id)
    }
  }

  @Test
  fun `a restored library hides books without a matching owner and clears the old selection`() =
    runTest {
      val mine = serverBook(account = account).content
      val other = serverBook(account = account.copy(userId = "other")).content
      val legacy = mine.copy(id = BookId("abs://item/dune"))
      coEvery { contents.all() } returns listOf(mine, other, legacy, freeBook().content)
      current.selectPlaying(legacy.id)

      sync.hideOtherAccounts(account)

      assertEquals(null, current.data.first())
      coVerify { books.updateBooks(setOf(other.id, legacy.id), any()) }
    }

  @Test
  fun `a server response for a different listener cannot start a sync`() = runTest {
    coEvery { api.me() } returns AbsUser("other", "other", mediaProgress = firstProgress)
    sync.syncNow(account)
    coVerify(exactly = 0) { progressSync.syncAll(any(), any(), any(), any(), any()) }
    coVerify(exactly = 0) {
      librarySync.sync(any(), any(), any())
    }
  }

  @Test
  fun `a note at 90 seconds waits for the playing book to grow from 60 to 120 seconds`() =
    runBlocking {
      val old = serverBook("item", account)
      val longer = old.copy(chapters = listOf(old.chapters.single().copy(duration = 120_000L)))
      val saved = CompletableDeferred<Bookmark>()
      val notes =
        mockk<BookmarkRepo> {
          coEvery { bookmarks(any()) } returns emptyList()
          coEvery { replaceBookmark(null, any()) } answers { saved.complete(secondArg()) }
        }
      val sync =
        createSync(
          BookmarkSync(
            mockk { every { authenticatedApi(account) } returns api },
            notes,
            SyncedBookmarksStore(MemoryDataStore(emptyMap())),
            accountStore,
          ),
        )
      state.value = PlayStateManager.PlayState.Playing(old.id)
      coEvery { books.all() } returnsMany listOf(listOf(old), listOf(longer))
      coEvery { api.me() } returns
        AbsUser(
          account.userId,
          account.username,
          mediaProgress = secondProgress,
          bookmarks = listOf(AbsBookmark("item", "Here", 90.0)),
        )
      coEvery { librarySync.sync(account, any(), any()) } answers
        {
          secondArg<MutableMap<BookId, FileChangeResult>>()[old.id] = FileChangeResult.Deferred
        } andThen
        Unit
      try {
        sync.syncNow(account)
        coVerify(exactly = 0) {
          val _ = notes.bookmarks(any())
          val _ = notes.replaceBookmark(any(), any())
        }
        coVerify { progressSync.syncAll(account, secondProgress, 0L, pendingFiles = setOf(old.id)) }
        state.value = PlayStateManager.PlayState.Paused
        assertEquals(90_000L, withTimeout(5_000) { saved.await() }.time)
      } finally {
        sync.cancel()
      }
    }

  @Test
  fun `a library error after a deferred replacement keeps an 80 second note off the old 60 second file`() =
    runTest {
      val old = serverBook("item", account)
      val other = serverBook("other", account)
      val longer = item(listOf(track(1, 0.0, 100.0, "a.mp3")))
      val notes = listOf(AbsBookmark("item", "Here", 80.0))
      coEvery { api.me() } returns
        AbsUser(account.userId, account.username, mediaProgress = firstProgress, bookmarks = notes)
      coEvery { api.libraryItems(any(), any(), any()) } returns
        LibraryItemsResponse(results = listOf(longer), total = 1)
      coEvery { api.items(any()) } returns BatchGetResponse(listOf(longer))
      coEvery { api.libraries() } throws
        HttpException(Response.error<Unit>(500, "".toResponseBody()))
      coEvery { books.all() } returns listOf(old, other)
      val library =
        LibrarySync(
          mockk { every { authenticatedApi(account) } returns api },
          mockk<BookContentRepo>(relaxUnitFun = true) {
            coEvery { all() } returns listOf(old.content)
            coEvery { get(old.id) } returns old.content
          },
          books,
          mockk<ChapterRepo>(relaxUnitFun = true) {
            coEvery { get(old.content.currentChapter) } returns old.chapters.single()
          },
          mockk(),
          accountStore,
          FileChangePlayback { _, _ -> FileChangeResult.Deferred },
        )
      val sync = createSync(bookmarkSync, library)
      state.value = PlayStateManager.PlayState.Playing(old.id)
      try {
        sync.syncNow(account)
        sync.refreshProgress(old.id)

        coVerify {
          progressSync.syncAll(
            account,
            firstProgress,
            0L,
            beforeLibrary = true,
            pendingFiles = emptySet(),
          )
        }
        coVerify {
          progressSync.syncAll(
            account,
            firstProgress,
            0L,
            beforeLibrary = true,
            pendingFiles = setOf(old.id),
          )
        }
        coVerify { bookmarkSync.sync(account, notes, listOf(other)) }
        coVerify(exactly = 0) { progressSync.pull(account, old.id) }
      } finally {
        sync.cancel()
      }
    }

  @Test
  fun `a rejected file change waits for a new sync and leaves other books free`() = runTest {
    val waiting = serverBook("item", account)
    val other = serverBook("other", account)
    coEvery { books.all() } returns listOf(waiting, other)
    coEvery { librarySync.sync(account, any(), any()) } answers
      {
        secondArg<MutableMap<BookId, FileChangeResult>>()[waiting.id] = FileChangeResult.Rejected
      }

    sync.syncNow(account)
    sync.refreshProgress(waiting.id)

    coVerify { bookmarkSync.sync(account, bookmarks, listOf(other)) }
    coVerify { progressSync.syncAll(account, secondProgress, 0L, pendingFiles = setOf(waiting.id)) }
    coVerify(exactly = 0) { progressSync.pull(account, waiting.id) }
    coVerify(exactly = 1) {
      librarySync.sync(account, any(), any())
    }
  }

  private suspend fun assertSyncCountAfter(expected: Int, trigger: () -> Unit) {
    val syncJob = CompletableDeferred<Job>()
    coEvery { librarySync.sync(account, any(), any()) } coAnswers
      {
        val _ = syncJob.complete(currentCoroutineContext().job)
      }

    trigger()
    withTimeout(5_000) { syncJob.await().join() }
    coVerify(exactly = expected) { librarySync.sync(account, any(), any()) }
  }

  @Test
  fun `a forced sync waits for the running bookmark sync`() = runBlocking {
    val started = CompletableDeferred<Job>()
    val resume = CompletableDeferred<Unit>()
    coEvery { bookmarkSync.sync(account, bookmarks, emptyList()) } coAnswers
      {
        started.complete(currentCoroutineContext().job)
        resume.await()
      }

    try {
      sync.sync(force = true)
      val running = withTimeout(5_000) { started.await() }
      sync.sync(force = true)
      coVerify(exactly = 1) { librarySync.sync(account, any(), any()) }
      resume.complete(Unit)
      withTimeout(5_000) { running.join() }
      coVerify(exactly = 2) { bookmarkSync.sync(account, bookmarks, emptyList()) }
    } finally {
      sync.cancel()
    }
  }

  @Test
  fun `the initial sync runs when Android refuses to let Voice watch the network`() = runBlocking {
    val connectivityManager =
      mockk<ConnectivityManager> {
        every { registerDefaultNetworkCallback(any()) } throws SecurityException()
      }
    every { context.getSystemService(ConnectivityManager::class.java) } returns connectivityManager

    try {
      assertSyncCountAfter(1) { sync.start() }
    } finally {
      sync.cancel()
    }
  }

  @Test
  fun `a validated network triggers another sync after startup`() = runBlocking {
    val callback = slot<ConnectivityManager.NetworkCallback>()
    val connectivityManager =
      mockk<ConnectivityManager> {
        every { registerDefaultNetworkCallback(capture(callback)) } returns Unit
      }
    every { context.getSystemService(ConnectivityManager::class.java) } returns connectivityManager
    val capabilities =
      mockk<NetworkCapabilities> {
        every { hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) } returns true
      }

    try {
      assertSyncCountAfter(1) { sync.start() }
      assertSyncCountAfter(2) {
        callback.captured.onCapabilitiesChanged(mockk<Network>(), capabilities)
      }
    } finally {
      sync.cancel()
    }
  }

  @Test
  fun `the place of another device is there before the library is done`() = runTest {
    sync.syncNow(account)

    coVerifyOrder {
      progressSync.syncAll(
        account,
        firstProgress,
        0L,
        beforeLibrary = true,
        pendingFiles = emptySet(),
      )
      librarySync.sync(account, any(), any())
    }
  }

  @Test
  fun `a book the sync just fetched takes its place over after the library`() = runTest {
    sync.syncNow(account)

    coVerifyOrder {
      librarySync.sync(account, any(), any())
      progressSync.syncAll(
        account,
        secondProgress,
        0L,
        beforeLibrary = false,
        pendingFiles = emptySet(),
      )
      bookmarkSync.sync(account, bookmarks, emptyList())
    }
  }

  @Test
  fun `a response without bookmarks leaves local notes alone`() = runTest {
    coEvery { api.me() } returns
      audiobookshelfJson.decodeFromString<AbsUser>("""{"id":"user","username":"paul"}""")

    sync.syncNow(account)

    coVerify(exactly = 0) { bookmarkSync.sync(any(), any(), any()) }
  }

  @Test
  fun `an explicit empty bookmark list can confirm a deletion`() = runTest {
    coEvery { api.me() } returns
      audiobookshelfJson.decodeFromString<AbsUser>(
        """{"id":"user","username":"paul","bookmarks":[]}""",
      )

    sync.syncNow(account)

    coVerify(exactly = 1) { bookmarkSync.sync(account, emptyList(), emptyList()) }
  }

  @Test
  fun `a failed library refresh keeps the length check for both reads`() = runTest {
    coEvery { librarySync.sync(account, any(), any()) } throws
      HttpException(Response.error<Unit>(500, "".toResponseBody()))

    sync.syncNow(account)

    coVerify {
      progressSync.syncAll(
        account,
        firstProgress,
        0L,
        beforeLibrary = true,
        pendingFiles = emptySet(),
      )
    }
    coVerify {
      progressSync.syncAll(
        account,
        secondProgress,
        0L,
        beforeLibrary = true,
        pendingFiles = emptySet(),
      )
    }
  }

  @Test
  fun `a server that can't be reached syncs nothing`() = runTest {
    coEvery { api.me() } throws IOException()

    sync.syncNow(account)

    assertEquals(ServerReachability.Unreachable, sync.reachability.value)
    coVerify(exactly = 0) { progressSync.syncAll(any(), any(), any(), any(), any()) }
    coVerify(exactly = 0) {
      librarySync.sync(any(), any(), any())
    }
  }

  @Test
  fun `a full sync imports book listening from all pages except this device`() = runTest {
    coEvery { api.listeningSessions(page = 0, itemsPerPage = any()) } returns
      audiobookshelfJson.decodeFromString<ListeningSessionsResponse>(
        """
          {"numPages":2,"sessions":[
            {"id":"a","libraryItemId":"item","mediaType":"book","displayTitle":"First","deviceInfo":{"id":"other","deviceId":"phone"},"startedAt":100,"timeListening":10},
            {"id":"b","libraryItemId":"pod","mediaType":"podcast","episodeId":"episode","displayTitle":"Episode","startedAt":100,"timeListening":20}
          ]}
        """,
      )
    coEvery { api.listeningSessions(page = 1, itemsPerPage = any()) } returns
      audiobookshelfJson.decodeFromString<ListeningSessionsResponse>(
        """
          {"numPages":2,"sessions":[
            {"id":"c","libraryItemId":"outside","mediaType":"book","displayTitle":"Second","deviceInfo":{"id":"phone","deviceId":"tablet"},"startedAt":200,"timeListening":30.25},
            {"id":"d","libraryItemId":null,"bookId":"older","mediaType":"book","displayTitle":"Third","deviceInfo":null,"startedAt":50,"timeListening":15}
          ]}
        """,
      )

    sync.syncNow(account)

    val source = slot<String>()
    val sessions = slot<List<ServerListeningSession>>()
    coVerify { stats.saveServerSessions(capture(source), capture(sessions)) }
    assertEquals(
      listOf(
        ServerListeningSession(
          source.captured,
          "c",
          account.bookId("outside"),
          "Second",
          200,
          30250,
          null,
        ),
        ServerListeningSession(
          source.captured,
          "d",
          account.bookId("book:older"),
          "Third",
          50,
          15000,
          null,
        ),
      ),
      sessions.captured,
    )
  }

  @Test
  fun `each server request captures its own revision before reading`() = runTest {
    every { progressSync.beginRead() } returnsMany listOf(10L, 15L)
    sync.syncNow(account)

    coVerifyOrder {
      val _ = progressSync.beginRead()
      val _ = api.me()
      progressSync.syncAll(
        account,
        firstProgress,
        10L,
        beforeLibrary = true,
        pendingFiles = emptySet(),
      )
      val _ = progressSync.beginRead()
      val _ = api.me()
      progressSync.syncAll(
        account,
        secondProgress,
        15L,
        beforeLibrary = false,
        pendingFiles = emptySet(),
      )
    }
  }

  @Test
  fun `server finishes arrive even when all listening was local`() = runTest {
    coEvery { api.me() } returns
      audiobookshelfJson.decodeFromString<AbsUser>(
        """
        {"id":"user","username":"paul","mediaProgress":[
          {"libraryItemId":"item","isFinished":true,"finishedAt":700,"lastUpdate":800},
          {"libraryItemId":"pod","episodeId":"one","isFinished":true,"finishedAt":200},
          {"libraryItemId":"other","isFinished":false,"finishedAt":500}
        ]}
      """,
      )

    sync.syncNow(account)

    val sessions = slot<List<ServerListeningSession>>()
    coVerify { stats.saveServerSessions(any(), capture(sessions)) }
    val finish = sessions.captured.single()
    assertEquals("finish:item", finish.sessionId)
    assertEquals(account.bookId("item"), finish.bookId)
    assertEquals(700L, finish.finishedAtMillis)
    assertEquals(0L, finish.listenedMillis)
  }

  @Test
  fun `listening history belongs to one server and user across logins`() = runTest {
    for (login in
      listOf(
        account,
        account.copy(accessToken = "new"),
        account.copy(userId = "another"),
        account.copy(serverUrl = "https://another.example.com/"),
      )) {
      accountStore.updateData { login }
      coEvery { api.me() } returns AbsUser(login.userId, login.username)
      sync.syncNow(login)
    }

    val sources = mutableListOf<String>()
    coVerify { stats.saveServerSessions(capture(sources), any()) }
    assertEquals(3, sources.distinct().size)
    assertEquals(sources[0], sources[1])
  }

  @Test
  fun `a failed history page leaves the previous history and reachability intact`() = runTest {
    coEvery { api.listeningSessions(0, any()) } returns ListeningSessionsResponse(emptyList(), 2)
    coEvery { api.listeningSessions(1, any()) } throws IOException()

    sync.syncNow(account)

    assertEquals(ServerReachability.Reachable, sync.reachability.value)
    coVerify(exactly = 0) { stats.saveServerSessions(any(), any()) }
  }

  @Test
  fun `invalid listening times cannot extend the chart`() = runTest {
    coEvery { api.listeningSessions(0, any()) } returns
      audiobookshelfJson.decodeFromString<ListeningSessionsResponse>(
        """
          {"numPages":1,"sessions":[
            {"id":"a","libraryItemId":"item","mediaType":"book","displayTitle":"First","startedAt":-1,"timeListening":10},
            {"id":"b","libraryItemId":"item","mediaType":"book","displayTitle":"First","startedAt":9223372036854775807,"timeListening":10},
            {"id":"c","libraryItemId":"item","mediaType":"book","displayTitle":"First","startedAt":100,"timeListening":1e30}
          ]}
        """,
      )

    sync.syncNow(account)

    coVerify { stats.saveServerSessions(any(), emptyList()) }
  }
}
