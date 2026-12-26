package voice.core.audiobookshelf.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.mockk
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.runner.RunWith
import voice.core.audiobookshelf.MemoryBookRepository
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.AudiobookshelfAccount
import voice.core.audiobookshelf.account.SyncedBookmarksStore
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.audiobookshelf.api.AbsBookmark
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AbsUser
import voice.core.audiobookshelf.api.LibrariesResponse
import voice.core.audiobookshelf.api.LibraryItemsResponse
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.bookId
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.streamedBook
import voice.core.audiobookshelf.testAccount
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Bookmark
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.BookmarkRepo
import voice.core.data.repo.ChapterRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.LoadedProgressResult
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerController
import voice.core.playback.RemoteProgressImpl
import voice.core.playback.playstate.PlayStateManager

@RunWith(AndroidJUnit4::class)
class AccountSwitchTest {
  private val server = MockWebServer().apply { start() }
  private val first = testAccount.copy(serverUrl = server.url("/").toString())
  private val second = first.copy(userId = "second", accessToken = "second")
  private val otherServer = MockWebServer().apply { start() }
  private val elsewhere = first.copy(serverUrl = otherServer.url("/").toString())
  private val item = item(listOf(track(1, 0.0, 600.0, "book.mp3")))
  private val accounts = AccountStore(MemoryDataStore<Account?>(null))
  private val current = CurrentBookStore(MemoryDataStore<BookId?>(null)) { true }
  private val http = AudiobookshelfHttp(accounts, OkHttpClient())
  private val legacy =
    streamedBook("abs://item/item", "abs://item/item/track/1/ino1").update {
      it.copy(status = BookCategory.CURRENT, isActive = false, positionInChapter = 25_000)
    }
  private val progress = SyncedProgressStore(MemoryDataStore(emptyMap()))
  private val titles = SyncedBookmarksStore(MemoryDataStore(emptyMap()))
  private val stored = MemoryBookRepository(book(first), book(second), book(elsewhere), legacy)
  private val books =
    object : BookRepository by stored {
      override suspend fun all(): List<Book> = stored.all().filter { it.content.isActive }
    }
  private val contents =
    mockk<BookContentRepo> {
      coEvery { all() } coAnswers { stored.all().map { it.content } }
    }
  private val chapters =
    mockk<ChapterRepo> {
      coEvery { get(any<ChapterId>()) } coAnswers
        {
          stored.all().flatMap { it.chapters }.single { it.id == firstArg() }
        }
    }
  private val notes = mutableMapOf<Bookmark.Id, Bookmark>()
  private val bookmarks =
    mockk<BookmarkRepo> {
      coEvery { bookmarks(any()) } coAnswers
        {
          val chapters = firstArg<BookContent>().chapters
          notes.values.filter { it.chapterId in chapters }
        }
      coEvery { replaceBookmark(any(), any()) } coAnswers
        {
          val expected = firstArg<Bookmark?>()
          val replacement = secondArg<Bookmark?>()
          val id = (expected ?: checkNotNull(replacement)).id
          if (notes[id] != expected) return@coAnswers false
          if (replacement == null) notes.remove(id) else notes[id] = replacement
          true
        }
      coEvery { addBookmark(any()) } coAnswers
        {
          val note = firstArg<Bookmark>()
          notes[note.id] = note
        }
      coEvery { deleteBookmark(any()) } coAnswers
        {
          val _ = notes.remove(firstArg<Bookmark.Id>())
        }
    }
  private val player =
    mockk<PlayerController>(relaxUnitFun = true) {
      coEvery { livePlaybackState(any()) } returns null
      coEvery { livePlaybackState() } returns null
      coEvery { savePositionForSync(any()) } returns true
    }
  private val state = PlayStateManager()
  private val downloads = mockk<AudiobookshelfDownloads>(relaxUnitFun = true)
  private val sync =
    AudiobookshelfSync(
      accounts,
      http,
      LibrarySync(
        http,
        contents,
        books,
        chapters,
        mockk(),
        accounts,
        PlaybackCoordinator(state, mockk(relaxUnitFun = true)),
      ),
      ProgressSync(
        http,
        books,
        progress,
        state,
        player,
        RemoteProgressImpl(
          books,
          PlaybackCoordinator(state, mockk(relaxUnitFun = true)),
          mockk { coEvery { applyIfLoaded(any()) } returns LoadedProgressResult.NotLoaded },
          LastPlaybackSpeedStore(MemoryDataStore(1F)),
        ),
        accounts,
      ),
      BookmarkSync(http, books, bookmarks, titles, accounts),
      downloads,
      player,
      mockk(),
      mockk(relaxUnitFun = true),
      books,
      contents,
      state,
      mockk(),
      current,
    )
  private val connection =
    AudiobookshelfAccount(
      accounts,
      http,
      mockk(),
      sync,
      downloads,
      current,
      player,
      mockk(relaxUnitFun = true),
    )
  private val note = AbsBookmark("item", "First", 40.0)
  private val original =
    AbsUser(
      first.userId,
      first.username,
      mediaProgress = listOf(place(120.0, 2000)),
      bookmarks = listOf(note),
    )
  private val other = AbsUser(second.userId, second.username)

  @After
  fun close() {
    server.close()
    otherServer.close()
  }

  @Test
  fun `unowned changes and comparison data stay local even before the old book is hidden`() =
    runTest {
      stored.updateBook(legacy.id) { it.copy(isActive = true) }
      val local =
        Bookmark(
          legacy.id,
          legacy.content.currentChapter,
          "Private",
          40_000,
          legacy.content.addedAt,
          Bookmark.Id.random(),
        )
      notes[local.id] = local
      val previous = SyncedProgress(10_000, false, 1)
      progress.updateData { mapOf(legacy.id.value to previous) }
      titles.updateData { mapOf("item@40" to "Old") }

      assertTrue(syncAs(first, original).isEmpty())
      sync.hideOtherAccounts(first)
      assertTrue(syncAs(first, original).isEmpty())

      assertEquals(legacy, stored.get(legacy.id))
      assertEquals(previous, progress.data.first()[legacy.id.value])
      assertEquals("Old", titles.data.first()["item@40"])
      assertEquals(local, notes[local.id])
      assertEquals("First", notes.values.single { it.bookId == first.bookId(item.id) }.title)
    }

  @Test
  fun `the same listener and item on a different server cannot claim offline changes`() = runTest {
    leaveFirst {
      val saved = notes.values.single()
      notes[saved.id] = saved.copy(title = "Edited")
    }
    assertTrue(
      syncAs(elsewhere, original.copy(mediaProgress = emptyList(), bookmarks = emptyList()))
        .isEmpty(),
    )
    assertEquals(0, books.get(elsewhere.bookId(item.id))!!.position)
    leave()
    assertEquals("PATCH", syncAs(first, original).single().method)
    assertTrue(
      syncAs(first, original.copy(bookmarks = listOf(note.copy(title = "Edited")))).isEmpty(),
    )
  }

  @Test
  fun `a listener who never started the book gets neither the place nor the note`() = runTest {
    leaveFirst()
    assertTrue(syncAs(second, other).isEmpty())
    assertEquals(0, books.get(second.bookId(item.id))!!.position)
    assertEquals(first.bookId(item.id), notes.values.single().bookId)
  }

  @Test
  fun `the second listener keeps an older place and the first gets their own place back`() =
    runTest {
      switchAndReturn(1000)
    }

  @Test
  fun `a newer place does not follow the second listener back to the first`() = runTest {
    switchAndReturn(3000)
  }

  private suspend fun switchAndReturn(lastUpdate: Long) {
    leaveFirst()
    assertTrue(
      syncAs(second, other.copy(mediaProgress = listOf(place(210.0, lastUpdate)))).isEmpty(),
    )
    assertEquals(210_000, books.get(second.bookId(item.id))!!.position)
    leave()
    assertTrue(syncAs(first, original).isEmpty())
    assertEquals(120_000, books.get(first.bookId(item.id))!!.position)
  }

  @Test
  fun `a position changed offline goes up only for its owner`() = runTest {
    leaveFirst()
    books.updateBook(first.bookId(item.id)) {
      it.copy(status = BookCategory.CURRENT, positionInChapter = 165_000)
    }
    assertTrue(syncAs(second, other).isEmpty())
    leave()
    val write = syncAs(first, original).single()
    assertEquals("/api/me/progress/item", write.url.encodedPath)
    assertTrue(write.body!!.utf8().contains("165.0"))
    assertTrue(syncAs(first, original.copy(mediaProgress = listOf(place(165.0, 4000)))).isEmpty())
  }

  @Test
  fun `an offline edit and a new note wait for their own login and go up once`() = runTest {
    leaveFirst {
      val saved = notes.values.single()
      notes[saved.id] = saved.copy(title = "Edited")
      val added = saved.copy(id = Bookmark.Id.random(), time = 65_000, title = "Offline")
      notes[added.id] = added
    }
    assertTrue(
      syncAs(second, other.copy(bookmarks = listOf(note.copy(title = "Second")))).isEmpty(),
    )
    assertEquals("Second", notes.values.single { it.bookId == second.bookId(item.id) }.title)
    leave()
    val requests = syncAs(first, original)
    assertEquals(listOf("PATCH", "POST"), requests.map { it.method })
    assertTrue(requests.first().body!!.utf8().contains("Edited"))
    assertTrue(requests.last().body!!.utf8().contains("Offline"))
    assertTrue(
      syncAs(
          first,
          original.copy(
            bookmarks = listOf(note.copy(title = "Edited"), AbsBookmark("item", "Offline", 65.0)),
          ),
        )
        .isEmpty(),
    )
  }

  @Test
  fun `an offline deletion waits for its own login even with another note at the same second`() =
    runTest {
      leaveFirst { notes.clear() }
      assertTrue(
        syncAs(second, other.copy(bookmarks = listOf(note.copy(title = "Second")))).isEmpty(),
      )
      assertEquals("Second", notes.values.single().title)
      leave()
      val request = syncAs(first, original).single()
      assertEquals("DELETE", request.method)
      assertEquals("/api/me/item/item/bookmark/40", request.url.encodedPath)
    }

  private suspend fun leaveFirst(edit: () -> Unit = {}) {
    assertTrue(syncAs(first, original).isEmpty())
    current.selectPlaying(first.bookId(item.id))
    assertEquals(120_000, books.get(first.bookId(item.id))!!.position)
    assertEquals("First", notes.values.single().title)
    edit()
    leave()
    assertNull(current.data.first())
    assertFalse(books.get(first.bookId(item.id))!!.content.isActive)
  }

  private suspend fun leave() {
    val server = server(accounts.data.first()!!)
    connection.signOut()
    assertEquals("/logout", server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath)
  }

  private fun server(account: Account) =
    if (account.serverUrl == elsewhere.serverUrl) otherServer else server

  private suspend fun syncAs(account: Account, user: AbsUser): List<RecordedRequest> {
    val server = server(account)
    val login = accounts.updateData { it ?: account.copy(loginId = Uuid.random()) }!!
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
          when (request.url.encodedPath) {
            "/api/me" -> json(user)
            "/api/libraries/library/items" -> json(LibraryItemsResponse(listOf(item), 1))
            "/api/libraries" -> json(LibrariesResponse(emptyList()))
            else -> MockResponse()
          }
      }
    val start = server.requestCount
    sync.syncNow(login)
    val requests = List(server.requestCount - start) { server.takeRequest(1, TimeUnit.SECONDS)!! }
    assertTrue(requests.all { it.headers["Authorization"] == "Bearer ${account.accessToken}" })
    assertEquals(2, requests.count { it.url.encodedPath == "/api/me" })
    assertTrue(books.get(account.bookId(item.id))!!.content.isActive)
    return requests.filter { it.method != "GET" }
  }

  private inline fun <reified T> json(value: T) =
    MockResponse(body = audiobookshelfJson.encodeToString(value))

  private fun place(seconds: Double, date: Long) =
    AbsMediaProgress(
      libraryItemId = item.id,
      duration = 600.0,
      currentTime = seconds,
      lastUpdate = date,
    )

  private fun book(account: Account): Book {
    val chapters = item.chapters(account)!!
    val content = item.toBookContent(account, chapters, existing = null).copy(isActive = false)
    return Book(content, chapters, CustomMetadata(content.id))
  }
}
