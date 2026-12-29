package voice.core.audiobookshelf.sync

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import retrofit2.Response
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.SyncedBookmarksStore
import voice.core.audiobookshelf.api.AbsBookmark
import voice.core.audiobookshelf.api.AbsChapter
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.api.BookmarkRequest
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.data.Book
import voice.core.data.Bookmark
import voice.core.data.CustomMetadata
import voice.core.data.repo.BookmarkRepo
import voice.core.store.Store

class BookmarkSyncTest {

  private val server = MockWebServer()
  private lateinit var account: Account

  private val item =
    item(
      tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")),
      chapters = listOf(AbsChapter(0.0, 60.0, "One"), AbsChapter(60.0, 120.0, "Two")),
      id = "item",
    )
  private val chapters by lazy { item.chapters(account)!! }
  private val book by lazy {
    item.toBookContent(account, chapters, existing = null).let {
      Book(it, chapters, CustomMetadata(it.id))
    }
  }
  private val books by lazy { listOf(book) }
  private val accounts by lazy { AccountStore(Store<Account?>(account)) }
  private val synced = Store<Map<String, String>>(emptyMap())
  private val bookmarkRepo =
    mockk<BookmarkRepo>(relaxUnitFun = true) {
      coEvery { bookmarks(any()) } returns emptyList()
      coEvery { replaceBookmark(any(), any()) } returns true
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
  fun `a server deletion cannot remove the surviving note after a collision`() = runTest {
    val original = mapOf("${book.id.value}@30" to "Old")
    synced.updateData { original }
    val other = bookmark(chapter = 0, timeMs = 30_800, title = "Old")
    hasBookmarks(bookmark(chapter = 0, timeMs = 30_100, title = "Old"), other)
    val sync = bookmarkSync()

    sync.sync(account, emptyList(), books)

    assertEquals(0, server.requestCount)
    hasBookmarks(other)
    server.enqueue(MockResponse(code = 200))
    sync.sync(account, emptyList(), books)

    assertEquals("POST", server.takeRequest(1, TimeUnit.SECONDS)!!.method)
    assertEquals(original, synced.data.first())
    coVerify(exactly = 0) {
      val _ = bookmarkRepo.replaceBookmark(any(), any())
    }
  }

  @Test
  fun `two local notes in one second stay here while another second syncs`() = runTest {
    hasBookmarks(
      bookmark(chapter = 0, timeMs = 30_100, title = "First"),
      bookmark(chapter = 0, timeMs = 30_800, title = "Second"),
      bookmark(chapter = 0, timeMs = 35_200, title = "Unique"),
    )
    repeat(2) { server.enqueue(MockResponse(code = 200)) }

    bookmarkSync().sync(account, emptyList(), books)

    assertEquals(1, server.requestCount)
    assertEquals(mapOf("${book.id.value}@35" to "Unique"), synced.data.first())
  }

  @Test
  fun `a local deletion cannot remove the surviving server note after a collision`() = runTest {
    val original = mapOf("${book.id.value}@30" to "Old")
    synced.updateData { original }
    val other = AbsBookmark("item", "Old", 30.4)
    val sync = bookmarkSync()
    server.enqueue(MockResponse(code = 200))

    sync.sync(account, listOf(AbsBookmark("item", "Old", 30.1), other), books)
    sync.sync(account, listOf(other), books)

    assertEquals(0, server.requestCount)
    assertEquals(original, synced.data.first())
    coVerify(exactly = 1) {
      val _ = bookmarkRepo.replaceBookmark(null, match { it.time == 30_400L })
    }
  }

  @Test
  fun `a rename survives a deletion on the other device`() = runTest {
    val localKey = "${book.id.value}@30"
    val remoteKey = "${book.id.value}@40"
    synced.updateData { mapOf(localKey to "Old", remoteKey to "Old") }
    hasBookmarks(bookmark(chapter = 0, timeMs = 30_100, title = "Here"))
    server.enqueue(MockResponse(code = 200))

    bookmarkSync().sync(account, listOf(AbsBookmark("item", "There", 40.0)), books)

    assertEquals("POST", server.takeRequest(1, TimeUnit.SECONDS)!!.method)
    assertEquals(mapOf(localKey to "Here", remoteKey to "There"), synced.data.first())
    coVerify(exactly = 1) {
      val _ = bookmarkRepo.replaceBookmark(null, match { it.title == "There" })
    }
  }

  @Test
  fun `different notes at the same second cannot establish a shared title`() = runTest {
    hasBookmarks(bookmark(chapter = 0, timeMs = 30_100, title = "Here"))
    val sync = bookmarkSync()

    repeat(2) { sync.sync(account, listOf(AbsBookmark("item", "There", 30.6)), books) }

    assertEquals(emptyMap(), synced.data.first())
    assertEquals(0, server.requestCount)
    coVerify(exactly = 0) {
      val _ = bookmarkRepo.replaceBookmark(any(), any())
    }
  }

  @Test
  fun `a rename during an upload stays pending for the next sync`() = runTest {
    val note = bookmark(chapter = 0, timeMs = 30_100, title = "Here")
    val key = "${book.id.value}@30"
    synced.updateData { mapOf(key to "Old") }
    hasBookmarks(note)
    val api = mockk<AudiobookshelfApi>()
    coEvery { api.updateBookmark("item", BookmarkRequest(30.6, "Here")) } coAnswers
      {
        hasBookmarks(note.copy(title = "Latest"))
        Response.success(Unit)
      }
    coEvery { api.updateBookmark("item", BookmarkRequest(30.6, "Latest")) } returns
      Response.success(Unit)
    val sync = bookmarkSync(mockk { every { authenticatedApi(account) } returns api })

    sync.sync(account, listOf(AbsBookmark("item", "There", 30.6)), books)
    assertEquals("Here", synced.data.first()[key])
    sync.sync(account, listOf(AbsBookmark("item", "Here", 30.6)), books)

    assertEquals("Latest", synced.data.first()[key])
    coVerify(exactly = 1) {
      val _ = api.updateBookmark("item", BookmarkRequest(30.6, "Latest"))
    }
  }

  @Test
  fun `a bookmark set here goes to the server, named after its chapter`() = runTest {
    hasBookmarks(bookmark(chapter = 1, timeMs = 20_000, title = null))
    server.enqueue(MockResponse(code = 200))

    bookmarkSync().sync(account, emptyList(), books)

    val request = server.takeRequest(1, TimeUnit.SECONDS)!!
    assertEquals("POST", request.method)
    assertEquals("/api/me/item/item/bookmark", request.url.encodedPath)
    val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
    assertEquals(80.0, body.getValue("time").jsonPrimitive.double)
    assertEquals("Two", body.getValue("title").jsonPrimitive.content)
    assertEquals(mapOf("${book.id.value}@80" to "Two"), synced.data.first())
    coVerify(exactly = 0) {
      val _ = bookmarkRepo.replaceBookmark(any(), any())
    }
  }

  @Test
  fun `a chapter rename preserves the new server note`() =
    checkServerChange("New chapter", "My only note")

  @Test
  fun `a server note that matches the new chapter name becomes the local note`() =
    checkServerChange("New chapter", "New chapter")

  @Test fun `a chapter rename respects a server deletion`() = checkServerChange("New chapter", null)

  @Test
  fun `an untitled bookmark receives the new server note`() =
    checkServerChange("One", "My only note")

  @Test fun `an untitled bookmark respects a server deletion`() = checkServerChange("One", null)

  @Test
  fun `a server edit replaces a note cleared here`() =
    checkServerChange("One", "New note", originalNote = "My note")

  @Test
  fun `a server deletion removes a bookmark after its note was cleared here`() =
    checkServerChange("One", null, originalNote = "My note")

  private fun checkServerChange(
    chapterTitle: String,
    note: String?,
    originalNote: String? = null,
  ) = runTest {
    val local = bookmark(0, 30_000, null)
    hasBookmarks(local.copy(title = originalNote))
    server.enqueue(MockResponse(code = 200))
    bookmarkSync().sync(account, emptyList(), books)
    val request = server.takeRequest(1, TimeUnit.SECONDS)!!
    assertEquals("POST", request.method)
    val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
    assertEquals(originalNote ?: "One", body.getValue("title").jsonPrimitive.content)

    hasBookmarks(local)
    val chapters = listOf(AbsChapter(0.0, 60.0, chapterTitle), AbsChapter(60.0, 120.0, "Two"))
    val changed = item.copy(media = item.media.copy(chapters = chapters))
    val updated = Book(book.content, changed.chapters(account)!!, book.custom)
    val remote = note?.let { listOf(AbsBookmark("item", it, 30.0)) }.orEmpty()
    server.enqueue(MockResponse(code = 200))
    bookmarkSync().sync(account, remote, listOf(updated))

    assertNull(server.takeRequest(0, TimeUnit.SECONDS)?.method)
    coVerify(exactly = 1) {
      val _ = bookmarkRepo.replaceBookmark(local, note?.let { local.copy(title = it) })
    }
    assertEquals(note, synced.data.first()["${book.id.value}@30"])
  }

  @Test
  fun `a chapter rename updates an unchanged title on the server`() = runTest {
    val key = "${book.id.value}@30"
    synced.updateData { mapOf(key to "Old chapter") }
    hasBookmarks(bookmark(0, 30_000, null))
    server.enqueue(MockResponse(code = 200))

    bookmarkSync().sync(account, listOf(AbsBookmark("item", "Old chapter", 30.0)), books)

    val request = server.takeRequest(1, TimeUnit.SECONDS)!!
    assertEquals("PATCH", request.method)
    val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
    assertEquals("One", body.getValue("title").jsonPrimitive.content)
    assertEquals("One", synced.data.first()[key])
  }

  @Test
  fun `a bookmark from the server shows up here`() = runTest {
    bookmarkSync()
      .sync(account, listOf(AbsBookmark("item", "From the server", 30.0, createdAt = 1_000)), books)

    val added = slot<Bookmark>()
    coVerify(exactly = 1) {
      val _ = bookmarkRepo.replaceBookmark(null, capture(added))
    }
    val bookmark = added.captured
    assertEquals(chapters[0].id, bookmark.chapterId)
    assertEquals(30_000, bookmark.time)
    assertEquals("From the server", bookmark.title)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `a server bookmark beyond the old files arrives once when the longer files arrive`() =
    runTest {
      val short = book.copy(chapters = chapters.map { it.copy(duration = 30_000) })
      val remote = listOf(AbsBookmark("item", "Later", 80.0))
      val sync = bookmarkSync()
      server.enqueue(MockResponse(code = 200))

      sync.sync(account, remote, books = listOf(short))

      assertEquals(emptyMap(), synced.data.first())
      coVerify(exactly = 0) {
        val _ = bookmarkRepo.replaceBookmark(any(), any())
      }

      sync.sync(account, remote, books)

      val added = slot<Bookmark>()
      coVerify(exactly = 1) {
        val _ = bookmarkRepo.replaceBookmark(null, capture(added))
      }
      assertEquals(chapters[1].id, added.captured.chapterId)
      assertEquals(20_000, added.captured.time)
      hasBookmarks(added.captured)
      sync.sync(account, remote, books)

      assertEquals(0, server.requestCount)
      assertEquals(mapOf("${book.id.value}@80" to "Later"), synced.data.first())
      coVerify(exactly = 1) {
        val _ = bookmarkRepo.replaceBookmark(any(), any())
      }
    }

  @Test
  fun `server times outside the book leave only their own seconds pending`() = runTest {
    val previous = mapOf("${book.id.value}@0" to "Start", "${book.id.value}@120" to "End")
    synced.updateData { previous }
    hasBookmarks(
      bookmark(chapter = 0, timeMs = 0, title = "Start"),
      bookmark(chapter = 0, timeMs = 30_000, title = "Middle"),
    )
    server.enqueue(MockResponse(code = 200))

    bookmarkSync()
      .sync(
        account,
        listOf(
          AbsBookmark("item", "Before", -0.1),
          AbsBookmark("item", "Middle", 30.0),
          AbsBookmark("item", "End", 120.1),
        ),
        books,
      )

    assertEquals(
      mapOf("${book.id.value}@0" to "Start", "${book.id.value}@30" to "Middle"),
      synced.data.first(),
    )
    assertEquals(0, server.requestCount)
    coVerify(exactly = 0) {
      val _ = bookmarkRepo.replaceBookmark(any(), any())
    }
  }

  @Test
  fun `a missing local note beyond the old end cannot delete the server note after a retry`() =
    runTest {
      val sync = bookmarkSync()
      val key = "${book.id.value}@80"
      synced.updateData { mapOf(key to "Later") }
      val remote = listOf(AbsBookmark("item", "Later", 80.0))
      val short = book.copy(chapters = chapters.map { it.copy(duration = 30_000) })
      server.enqueue(MockResponse(code = 200))

      sync.sync(account, remote, books = listOf(short))
      sync.sync(account, remote, books)

      assertEquals(0, server.requestCount)
      coVerify(exactly = 1) {
        val _ = bookmarkRepo.replaceBookmark(null, any())
      }
      assertEquals(mapOf(key to "Later"), synced.data.first())
    }

  @Test
  fun `a local note beyond a temporary end waits until both files return`() = runTest {
    val sync = bookmarkSync()
    val short = book.copy(chapters = chapters.map { it.copy(duration = 30_000) })
    val shared = mapOf("${book.id.value}@80" to "Later")
    synced.updateData { shared }
    hasBookmarks(bookmark(1, 50_000, "Later"), bookmark(1, 51_000, "New"))
    server.enqueue(MockResponse(code = 200))

    sync.sync(account, emptyList(), books = listOf(short))

    assertEquals(0, server.requestCount)
    assertEquals(shared, synced.data.first())
    coVerify(exactly = 0) {
      val _ = bookmarkRepo.replaceBookmark(any(), any())
    }
    hasBookmarks(bookmark(1, 20_000, "Later"), bookmark(1, 21_000, "New"))
    sync.sync(account, listOf(AbsBookmark("item", "Later", 80.0)), books)
    assertEquals(shared + ("${book.id.value}@81" to "New"), synced.data.first())
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `an untitled server bookmark stays untitled until the server deletes it`() = runTest {
    val sync = bookmarkSync()
    val remote = listOf(AbsBookmark("item", null, 30.0))
    server.enqueue(MockResponse(code = 200))
    sync.sync(account, remote, books)
    val added = slot<Bookmark>()
    coVerify(exactly = 1) {
      val _ = bookmarkRepo.replaceBookmark(null, capture(added))
    }
    assertNull(added.captured.title)
    hasBookmarks(added.captured)

    sync.sync(account, remote, books)
    assertEquals(0, server.requestCount)
    assertEquals(mapOf("${book.id.value}@30" to ""), synced.data.first())
    coVerify(exactly = 1) {
      val _ = bookmarkRepo.replaceBookmark(any(), any())
    }

    sync.sync(account, emptyList(), books)
    coVerify(exactly = 1) {
      val _ = bookmarkRepo.replaceBookmark(added.captured, null)
    }
    assertEquals(0, server.requestCount)
    assertEquals(emptyMap(), synced.data.first())
  }

  @Test
  fun `a bookmark deleted here is deleted on the server`() = runTest {
    synced.updateData { mapOf("${book.id.value}@30" to "Old") }
    server.enqueue(MockResponse(code = 200))

    bookmarkSync().sync(account, listOf(AbsBookmark("item", "Old", 30.0)), books)

    val request = server.takeRequest(1, TimeUnit.SECONDS)!!
    assertEquals("DELETE", request.method)
    assertEquals("/api/me/item/item/bookmark/30", request.url.encodedPath)
    assertEquals(emptyMap(), synced.data.first())
  }

  @Test
  fun `a bookmark deleted on the server is deleted here`() = runTest {
    synced.updateData { mapOf("${book.id.value}@30" to "Old") }
    val bookmark = bookmark(chapter = 0, timeMs = 30_000, title = "Old")
    hasBookmarks(bookmark)

    bookmarkSync().sync(account, emptyList(), books)

    coVerify {
      val _ = bookmarkRepo.replaceBookmark(bookmark, null)
    }
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `a bookmark recreated here after both sides deleted it goes to the server`() = runTest {
    val sync = bookmarkSync()
    synced.updateData { mapOf("${book.id.value}@30" to "Old", "other@30" to "Other") }
    sync.sync(account, emptyList(), books)

    val replacement = bookmark(chapter = 0, timeMs = 30_000, title = "New")
    hasBookmarks(replacement)
    server.enqueue(MockResponse(code = 200))
    sync.sync(account, emptyList(), books)

    coVerify(exactly = 0) {
      val _ = bookmarkRepo.replaceBookmark(replacement, null)
    }
    val request = server.takeRequest(1, TimeUnit.SECONDS)!!
    assertEquals("POST", request.method)
    val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
    assertEquals(30.0, body.getValue("time").jsonPrimitive.double)
    assertEquals("New", body.getValue("title").jsonPrimitive.content)
    assertEquals(mapOf("${book.id.value}@30" to "New", "other@30" to "Other"), synced.data.first())
  }

  @Test
  fun `a bookmark recreated on the server after both sides deleted it shows up here`() = runTest {
    val sync = bookmarkSync()
    synced.updateData { mapOf("${book.id.value}@30" to "Old") }
    sync.sync(account, emptyList(), books)

    server.enqueue(MockResponse(code = 200))
    sync.sync(account, listOf(AbsBookmark("item", "New", 30.0)), books)

    assertNull(server.takeRequest(0, TimeUnit.SECONDS))
    coVerify(exactly = 1) {
      val _ = bookmarkRepo.replaceBookmark(null, match { it.time == 30_000L && it.title == "New" })
    }
    assertEquals(mapOf("${book.id.value}@30" to "New"), synced.data.first())
  }

  @Test
  fun `a local rename during an import keeps the last shared title`() = runTest {
    val note = bookmark(chapter = 0, timeMs = 30_000, title = "Old")
    val key = "${book.id.value}@30"
    synced.updateData { mapOf(key to "Old") }
    hasBookmarks(note)
    coEvery { bookmarkRepo.replaceBookmark(note, note.copy(title = "Remote")) } returns false

    bookmarkSync().sync(account, listOf(AbsBookmark("item", "Remote", 30.0)), books)

    assertEquals("Old", synced.data.first()[key])
  }

  @Test
  fun `a waiting bookmark import cannot write after the same listener signs in again`() = runTest {
    accounts.withLoginLock {
      launch { bookmarkSync().sync(account, listOf(AbsBookmark("item", "Old", 30.0)), books) }
      runCurrent()
      coVerify {
        val _ = bookmarkRepo.bookmarks(book.content)
      }
      val _ = accounts.updateData { account.copy(loginId = Uuid.random()) }
    }
    runCurrent()

    coVerify(exactly = 0) {
      val _ = bookmarkRepo.replaceBookmark(any(), any())
    }
    assertEquals(emptyMap(), synced.data.first())
  }

  @Test
  fun `a reply after sign out cannot confirm a bookmark`() = runTest {
    hasBookmarks(bookmark(chapter = 0, timeMs = 30_000, title = "Here"))
    val api = mockk<AudiobookshelfApi>()
    coEvery { api.addBookmark("item", any()) } coAnswers
      {
        accounts.updateData { null }
        Response.success(Unit)
      }

    bookmarkSync(mockk { every { authenticatedApi(account) } returns api })
      .sync(account, emptyList(), books)

    assertEquals(emptyMap(), synced.data.first())
  }

  @Test
  fun `a title changed on the server comes over`() = runTest {
    synced.updateData { mapOf("${book.id.value}@30" to "Old") }
    val bookmark = bookmark(chapter = 0, timeMs = 30_000, title = "Old")
    hasBookmarks(bookmark)

    bookmarkSync().sync(account, listOf(AbsBookmark("item", "New", 30.0)), books)

    coVerify {
      val _ = bookmarkRepo.replaceBookmark(bookmark, bookmark.copy(title = "New"))
    }
    assertEquals(mapOf("${book.id.value}@30" to "New"), synced.data.first())
  }

  @Test
  fun `when both sides renamed a bookmark, the title of this device wins`() = runTest {
    synced.updateData { mapOf("${book.id.value}@30" to "Old") }
    hasBookmarks(bookmark(chapter = 0, timeMs = 30_000, title = "Here"))
    server.enqueue(MockResponse(code = 200))

    bookmarkSync().sync(account, listOf(AbsBookmark("item", "There", 30.0)), books)

    val request = server.takeRequest(1, TimeUnit.SECONDS)!!
    assertEquals("PATCH", request.method)
    assertEquals(
      "Here",
      Json.parseToJsonElement(request.body!!.utf8())
        .jsonObject
        .getValue("title")
        .jsonPrimitive
        .content,
    )
    coVerify(exactly = 0) {
      val _ = bookmarkRepo.replaceBookmark(any(), any())
    }
    assertEquals(mapOf("${book.id.value}@30" to "Here"), synced.data.first())
  }

  @Test
  fun `a bookmark another app set at a fraction of a second is deleted at its exact time`() =
    runTest {
      synced.updateData { mapOf("${book.id.value}@30" to "Old") }
      server.enqueue(MockResponse(code = 200))

      bookmarkSync().sync(account, listOf(AbsBookmark("item", "Old", 30.6)), books)

      assertEquals(
        "/api/me/item/item/bookmark/30.6",
        server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath,
      )
    }

  private fun hasBookmarks(vararg bookmarks: Bookmark) {
    coEvery { bookmarkRepo.bookmarks(book.content) } returns bookmarks.toList()
  }

  private fun bookmarkSync(
    http: AudiobookshelfHttp = AudiobookshelfHttp(accounts, OkHttpClient()),
  ): BookmarkSync {
    return BookmarkSync(
      http = http,
      bookmarkRepo = bookmarkRepo,
      syncedBookmarksStore = SyncedBookmarksStore(synced),
      accountStore = accounts,
    )
  }

  private fun bookmark(
    chapter: Int,
    timeMs: Long,
    title: String?,
  ) =
    Bookmark(
      bookId = book.id,
      chapterId = chapters[chapter].id,
      title = title,
      time = timeMs,
      addedAt = Instant.fromEpochMilliseconds(0),
      id = Bookmark.Id.random(),
    )
}
