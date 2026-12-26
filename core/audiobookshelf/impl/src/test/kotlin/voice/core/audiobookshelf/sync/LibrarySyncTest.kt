package voice.core.audiobookshelf.sync

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import java.io.File
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect.CloseSocket
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.api.AbsChapter
import voice.core.audiobookshelf.api.AbsLibrary
import voice.core.audiobookshelf.api.AbsLibraryItem
import voice.core.audiobookshelf.api.BatchGetRequest
import voice.core.audiobookshelf.api.BatchGetResponse
import voice.core.audiobookshelf.api.LibrariesResponse
import voice.core.audiobookshelf.api.LibraryItemsResponse
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.bookId
import voice.core.audiobookshelf.freeBook
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.streamedBook
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ChapterRepo
import voice.core.data.repo.FileChangeRepo
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult

class LibrarySyncTest {

  private val server = MockWebServer()
  private lateinit var accountStore: AccountStore
  private lateinit var account: Account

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
    accountStore = AccountStore(MemoryDataStore<Account?>(account))
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `opening a book updates its marks without changing the saved place or measured duration`() =
    runTest {
      val original = item(listOf(track(1, 0.0, 60.0, "book.m4b")))
      val old = original.chapters(account)!!.single().copy(duration = 61_000)
      val book = original.toBookContent(account, listOf(old), null)
      val edited =
        original.copy(media = original.media.copy(chapters = listOf(AbsChapter(0.0, 60.0, "New"))))
      server.enqueue(json(BatchGetResponse(listOf(edited))))
      val changes = FileChangeRepo { previous, files, remap, update ->
        assertEquals(listOf(edited.chapters(account)!!.single().copy(duration = 61_000)), files)
        val current = previous.copy(status = BookCategory.CURRENT, positionInChapter = 60_500)
        assertEquals(current, update(current))
        assertNull(remap(old.id, 12_000))
        true
      }

      val sync = librarySync(contentRepo(book), chapterRepo(listOf(old)), changes)
      assertEquals(BookChange.Marks, sync.refreshBook(account, book.id, mutableMapOf()))

      assertEquals(1, server.requestCount)
      val request = server.takeRequest()
      assertEquals("/api/items/batch/get", request.url.encodedPath)
      assertEquals(
        BatchGetRequest(listOf(original.id)),
        audiobookshelfJson.decodeFromString<BatchGetRequest>(request.body!!.utf8()),
      )
    }

  @Test
  fun `a new track order keeps download IDs and the book times of progress and bookmarks`() =
    runTest {
      val first = track(1, 0.0, 30.0, "a.mp3")
      val second = track(2, 30.0, 60.0, "b.mp3")
      val before = item(listOf(first, second))
      val edited =
        item(
          listOf(
            second.copy(index = 1, startOffset = 0.0),
            first.copy(index = 2, startOffset = 60.0),
          ),
          audioFiles = before.media.audioFiles!!,
        )
      val old = before.chapters(account)!!
      val book =
        before
          .toBookContent(account, old, null)
          .copy(
            status = BookCategory.CURRENT,
            currentChapter = old.first().id,
            positionInChapter = 10_000,
          )
      server.enqueue(json(BatchGetResponse(listOf(edited))))
      var saved: BookContent? = null
      val changes = FileChangeRepo { previous, files, remap, update ->
        assertEquals(old.reversed(), files)
        assertEquals(BookPosition(old.first().id, 15_000), remap(old.last().id, 45_000))
        saved = update(previous)
        true
      }
      val sync = librarySync(contentRepo(book), chapterRepo(old), changes)

      assertNull(sync.refreshBook(account, book.id, mutableMapOf()))

      assertEquals(
        book.copy(chapters = book.chapters.reversed(), currentChapter = old.last().id),
        saved,
      )
    }

  @Test
  fun `opening a book only requests downloads for replacement files`() = runTest {
    val track = track(1, 0.0, 60.0, "book.m4b")
    val original = item(listOf(track))
    val old = original.chapters(account)!!
    val book = original.toBookContent(account, old, null)
    val replacement = item(listOf(track), audioFiles = listOf(audioFile(track, "new")))
    server.enqueue(json(BatchGetResponse(listOf(replacement))))
    val changes = FileChangeRepo { _, files, _, _ ->
      assertEquals(replacement.chapters(account), files)
      true
    }

    val sync = librarySync(contentRepo(book), chapterRepo(old), changes)
    assertEquals(BookChange.Files, sync.refreshBook(account, book.id, mutableMapOf()))
  }

  @Test
  fun `offline, unchanged or invalid details leave the cached book alone`() = runTest {
    val item = item(listOf(track(1, 0.0, 60.0, "book.m4b")))
    val old = item.chapters(account)!!
    val book = item.toBookContent(account, old, null)
    val content = contentRepo(book)
    val chapters = chapterRepo(old)
    val changes = mockk<FileChangeRepo>()
    val sync = librarySync(content, chapters, changes)
    val changed =
      item.copy(media = item.media.copy(chapters = listOf(AbsChapter(0.0, 60.0, "New"))))
    val replies =
      listOf(
        MockResponse.Builder().onResponseStart(CloseSocket()).build(),
        MockResponse(code = 503),
        MockResponse(code = 200, body = "invalid"),
        json(BatchGetResponse(listOf(item))),
        json(BatchGetResponse(emptyList())),
        json(BatchGetResponse(listOf(changed.copy(id = "another")))),
        json(BatchGetResponse(listOf(changed.copy(mediaType = "podcast")))),
        json(BatchGetResponse(listOf(changed.copy(libraryId = "another")))),
        json(BatchGetResponse(listOf(changed.copy(isInvalid = true)))),
        json(BatchGetResponse(listOf(changed.copy(isMissing = true)))),
        json(BatchGetResponse(listOf(changed.copy(media = item.media.copy(audioFiles = null))))),
        json(BatchGetResponse(listOf(changed.copy(media = item.media.copy(tracks = emptyList()))))),
      )
    replies.forEach {
      server.enqueue(it)
      assertNull(sync.refreshBook(account, book.id, mutableMapOf()))
    }
    coVerify(exactly = 0) {
      val _ = changes.replace(any(), any(), any(), any())
      chapters.put(any<List<Chapter>>())
      content.put(any<List<BookContent>>())
    }
  }

  @Test
  fun `retrying a deferred file replacement ignores an unchanged timestamp`() = runTest {
    val track = track(1, 0.0, 60.0, "book.m4b")
    val original = item(listOf(track))
    val old = original.chapters(account)!!
    val book = original.toBookContent(account, old, null)
    val edited = item(listOf(track), audioFiles = listOf(audioFile(track, "new")))
    server.enqueue(json(LibraryItemsResponse(results = listOf(edited), total = 1)))
    server.enqueue(json(BatchGetResponse(listOf(edited))))
    server.enqueue(json(LibrariesResponse(emptyList())))
    val changes =
      mockk<FileChangeRepo> {
        coEvery { replace(any(), any(), any(), any()) } returns true
      }

    librarySync(contentRepo(book), chapterRepo(old), changes)
      .sync(account, mutableMapOf(), setOf(book.id))

    coVerify {
      val _ = changes.replace(book, edited.chapters(account)!!, any(), any())
    }
  }

  @Test
  fun `opening an inactive, unselected or foreign book sends no request`() = runTest {
    val item = item(listOf(track(1, 0.0, 60.0, "book.m4b")))
    val book = item.toBookContent(account, item.chapters(account)!!, null)
    val contents = contentRepo(book)
    val sync = librarySync(contents, mockk(), mockk())
    val other = account.copy(userId = "other").bookId(item.id)
    coEvery { contents.get(book.id) } returnsMany
      listOf(
        book.copy(isActive = false),
        book.copy(serverLibraryId = "other"),
      )
    repeat(2) { server.enqueue(MockResponse(code = 503)) }

    assertNull(sync.refreshBook(account, other, mutableMapOf()))
    repeat(2) { assertNull(sync.refreshBook(account, book.id, mutableMapOf())) }
    assertEquals(0, server.requestCount)
    coVerify(exactly = 0) {
      val _ = contents.get(other)
    }
  }

  @Test
  fun `a reply after signing in again cannot edit chapters`() = runTest {
    val item = item(listOf(track(1, 0.0, 60.0, "book.m4b")))
    val old = item.chapters(account)!!
    val book = item.toBookContent(account, old, null)
    val changes = mockk<FileChangeRepo>()
    val sync = librarySync(contentRepo(book), chapterRepo(old), changes)
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          val _ = runBlocking { accountStore.updateData { account.copy(loginId = Uuid.random()) } }
          val edited =
            item.copy(media = item.media.copy(chapters = listOf(AbsChapter(0.0, 60.0, "New"))))
          return json(BatchGetResponse(listOf(edited)))
        }
      }

    assertNull(sync.refreshBook(account, book.id, mutableMapOf()))

    assertEquals(1, server.requestCount)
    coVerify(exactly = 0) {
      val _ = changes.replace(any(), any(), any(), any())
    }
  }

  @Test
  fun `a book that didn't change gets its library, and the libraries their names`() = runTest {
    val item = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")))
    val chapters = item.chapters(account)!!
    val stored = item.toBookContent(account, chapters, existing = null).copy(serverLibraryId = null)
    val contentRepo = contentRepo(stored)
    val chapterRepo =
      mockk<ChapterRepo> {
        coEvery { get(any<ChapterId>()) } answers { chapters.find { it.id == firstArg() } }
      }

    sync(item, contentRepo, chapterRepo)

    coVerify { contentRepo.put(listOf(stored.copy(serverLibraryId = "library"))) }
    assertEquals(mapOf("library" to "Kids"), accountStore.data.first()?.libraryNames)
  }

  @Test
  fun `a late library response cannot rename libraries after the same listener signs in again`() =
    runTest {
      val next = account.copy(loginId = Uuid.random(), libraryNames = mapOf("library" to "New"))

      syncLargeLibrary(emptyContentRepo(), emptyList()) {
        val _ = runBlocking { accountStore.updateData { next } }
        LibrariesResponse(listOf(AbsLibrary("library", "Old", "book")))
      }

      assertEquals(next, accountStore.data.first())
    }

  @Test
  fun `a free book stays in the library when the server doesn't have it`() = runTest {
    val item = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")))
    val chapters = item.chapters(account)!!
    val stored = item.toBookContent(account, chapters, existing = null).copy(serverLibraryId = null)
    val gone = stored.copy(id = account.bookId("gone"))
    val freeBook = freeBook().content
    val contentRepo =
      mockk<BookContentRepo>(relaxUnitFun = true) {
        coEvery { all() } returns listOf(stored, gone, freeBook)
        coEvery { get(any<BookId>()) } answers { listOf(stored, gone).find { it.id == firstArg() } }
      }

    sync(item, contentRepo, chapterRepo(chapters))

    coVerify {
      contentRepo.put(
        listOf(stored.copy(serverLibraryId = "library"), gone.copy(isActive = false)),
      )
    }
  }

  @Test
  fun `a book the server flags gets its library and stays as it is`() = runTest {
    val item = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")))
    val stored =
      item
        .toBookContent(account, item.chapters(account)!!, existing = null)
        .copy(serverLibraryId = null)
    val contentRepo = contentRepo(stored)

    sync(item.copy(isMissing = true), contentRepo, chapterRepo = mockk())

    coVerify { contentRepo.put(listOf(stored.copy(serverLibraryId = "library"))) }
  }

  @Test
  fun `a restored book with or without its old cover stays separate from the account`() = runTest {
    val item = item(listOf(track(1, 0.0, 60.0, "a.mp3")))
    val legacy = streamedBook("abs://item/item", "abs://item/item/track/1/ino1").content
    val transferred = createTempFile().toFile()
    for (cover in listOf(transferred, File("missing.jpg"))) {
      val stored = legacy.copy(metadata = legacy.metadata.copy(cover = cover))
      val contents = contentRepo(stored)
      coEvery { contents.get(account.bookId(item.id)) } returns null
      val written = mutableListOf<List<BookContent>>()
      coEvery { contents.put(capture(written)) } returns Unit

      syncLargeLibrary(contents, listOf(item))

      val added = written.flatten().single()
      assertEquals(account.bookId(item.id), added.id)
      assertNull(added.metadata.cover)
    }
    assertTrue(transferred.exists())
  }

  @Test
  fun `an unchanged book returns with the same cover when its library is selected again`() =
    runTest {
      val item = item(listOf(track(1, 0.0, 60.0, "a.mp3")))
      val chapters = item.chapters(account)!!
      val content = item.toBookContent(account, chapters, existing = null)
      val contents = contentRepo(content.copy(isActive = false))
      val files = chapterRepo(chapters)

      sync(item, contents, files)

      coVerify { contents.put(listOf(content)) }
      coVerify(exactly = 0) { files.put(any<List<Chapter>>()) }
    }

  @Test
  fun `a change on the server gives the book a new cover URL for the same account`() = runTest {
    val before = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")), updatedAt = 1_000)
    val old = before.chapters(account)!!
    val stored = before.toBookContent(account, old, existing = null)
    val chapters = chapterRepo(old)
    val written = mutableListOf<List<BookContent>>()
    val contentRepo = contentRepo(stored)
    coEvery { contentRepo.put(capture(written)) } returns Unit
    val changed = before.copy(updatedAt = 2_000, media = before.media.copy(coverPath = "new.jpg"))
    server.enqueue(json(LibraryItemsResponse(results = listOf(changed), total = 1)))
    server.enqueue(json(BatchGetResponse(listOf(changed))))

    sync(changed, contentRepo, chapters, listed = true)

    val files = slot<List<Chapter>>()
    coVerify { chapters.put(capture(files)) }
    val updated = Book(written.flatten().single(), files.captured, CustomMetadata(stored.id))
    assertEquals("${stored.id.value}/cover?ts=2000", updated.coverUrl)
  }

  @Test
  fun `a library of 5,000 books is written in a few steps`() = runTest {
    val written = mutableListOf<List<BookContent>>()
    val contentRepo = emptyContentRepo()
    coEvery { contentRepo.put(capture(written)) } returns Unit

    syncLargeLibrary(contentRepo, items(5_000))

    val books = written.sumOf { it.size }
    val steps = written.count { it.isNotEmpty() }
    assertEquals(5_000, books)
    assertTrue(steps <= 5)
    coVerify(exactly = 0) { contentRepo.put(any<BookContent>()) }
  }

  @Test
  fun `a playing book keeps its old lengths while the next replacement succeeds`() = runTest {
    val before = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")), updatedAt = 1_000)
    val items = listOf(before, before.copy(id = "rejected"), before.copy(id = "other"))
    val old = items.flatMap { it.chapters(account)!! }
    val contents = items.map { it.toBookContent(account, it.chapters(account)!!, existing = null) }
    val stored =
      mockk<BookContentRepo>(relaxUnitFun = true) {
        coEvery { all() } returns contents
        coEvery { get(any<BookId>()) } answers { contents.single { it.id == firstArg<BookId>() } }
      }
    val changed = items.map {
      item(id = it.id, tracks = listOf(track(1, 0.0, 45.0, "a.mp3")), updatedAt = 2_000)
    }
    server.enqueue(json(LibraryItemsResponse(results = changed, total = changed.size)))
    server.enqueue(json(BatchGetResponse(changed)))
    server.enqueue(json(LibrariesResponse(emptyList())))
    val changes =
      mockk<FileChangeRepo> {
        coEvery { replace(any(), any(), any(), any()) } returns true
        coEvery { replace(contents[1], any(), any(), any()) } returns false
      }
    val playing = contents.first().id
    val chapters = chapterRepo(old)
    val sync =
      LibrarySync(
        AudiobookshelfHttp(accountStore, OkHttpClient()),
        stored,
        bookRepository(stored),
        chapters,
        changes,
        accountStore,
        FileChangePlayback { ids, save ->
          when {
            playing in ids -> FileChangeResult.Deferred
            save() -> FileChangeResult.Saved
            else -> FileChangeResult.Rejected
          }
        },
      )

    val pending = mutableMapOf<BookId, FileChangeResult>()
    sync.sync(account, pending, emptySet())
    assertEquals(
      mapOf(playing to FileChangeResult.Deferred, contents[1].id to FileChangeResult.Rejected),
      pending,
    )
    coVerify(exactly = 0) {
      chapters.put(match<List<Chapter>> { it.isNotEmpty() })
      val _ = changes.replace(contents.first(), any(), any(), any())
    }
    coVerify {
      val _ = changes.replace(contents.last(), any(), any(), any())
    }
  }

  @Test
  fun `new marks within the same file also replace the playlist`() = runTest {
    val tracks = listOf(track(1, 0.0, 60.0, "a.mp3"))
    val before = item(tracks, updatedAt = 1_000)
    val old = before.chapters(account)!!
    val content = before.toBookContent(account, old, existing = null)
    val marks = listOf(AbsChapter(0.0, 20.0, "One"), AbsChapter(20.0, 60.0, "Two"))
    val changed = item(tracks, chapters = marks)
    server.enqueue(json(LibraryItemsResponse(results = listOf(changed), total = 1)))
    server.enqueue(json(BatchGetResponse(listOf(changed))))
    val changes = mockk<FileChangeRepo>(relaxed = true)

    sync(changed, contentRepo(content), chapterRepo(old), changes, listed = true)

    coVerify {
      val _ = changes.replace(content, changed.chapters(account)!!, any(), any())
    }
  }

  @Test
  fun `a bookmark keeps the old book time when the first file gets shorter`() = runTest {
    val before =
      item(
        tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")),
        updatedAt = 1_000,
      )
    val old = before.chapters(account)!!
    val content = before.toBookContent(account, old, existing = null)
    var bookmark: BookPosition? = null
    var place: BookContent? = null
    val changes = FileChangeRepo { previous, _, remap, update ->
      bookmark = remap(old[1].id, 10_000)
      place =
        update(
          previous.copy(
            status = BookCategory.CURRENT,
            currentChapter = old[1].id,
            positionInChapter = 15_000,
          ),
        )
      true
    }
    val changed = item(tracks = listOf(track(1, 0.0, 50.0, "a.mp3"), track(2, 50.0, 70.0, "b.mp3")))
    server.enqueue(json(LibraryItemsResponse(results = listOf(changed), total = 1)))
    server.enqueue(json(BatchGetResponse(listOf(changed))))

    sync(changed, contentRepo(content), chapterRepo(old), changes, listed = true)

    assertEquals(BookPosition(old[1].id, 20_000), bookmark)
    assertEquals(25_000, place?.positionInChapter)
  }

  @Test
  fun `shorter files limit playback but preserve entry times for a later replacement`() = runTest {
    val before = item(tracks = listOf(track(1, 0.0, 100.0, "a.mp3")), updatedAt = 1_000)
    val old = before.chapters(account)!!
    val content =
      before
        .toBookContent(account, old, existing = null)
        .copy(status = BookCategory.CURRENT, positionInChapter = 80_000)
    val changed = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")))
    server.enqueue(json(LibraryItemsResponse(results = listOf(changed), total = 1)))
    server.enqueue(json(BatchGetResponse(listOf(changed))))
    var bookmark: BookPosition? = null
    var playback: BookContent? = null
    val changes = FileChangeRepo { previous, _, remap, update ->
      bookmark = remap(old.single().id, 80_000)
      playback = update(previous)
      true
    }

    sync(changed, contentRepo(content), chapterRepo(old), changes, listed = true)

    assertEquals(BookPosition(old.single().id, 80_000), bookmark)
    assertEquals(60_000, playback?.positionInChapter)
  }

  @Test
  fun `a seek while the sync stores a book keeps its place`() = runTest {
    val before = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")), updatedAt = 1_000)
    val previousChapters = before.chapters(account)!!
    var current = before.toBookContent(account, previousChapters, existing = null)
    val contentRepo =
      mockk<BookContentRepo> {
        coEvery { all() } answers { listOf(current) }
        coEvery { get(current.id) } answers { current }
        coEvery { put(any<List<BookContent>>()) } answers
          {
            firstArg<List<BookContent>>().forEach { current = it }
          }
      }
    val chapterRepo =
      mockk<ChapterRepo> {
        coEvery { get(any<ChapterId>()) } answers
          {
            previousChapters.find { it.id == firstArg() }
          }
        coEvery { put(any<List<Chapter>>()) } answers
          {
            current = current.copy(status = BookCategory.CURRENT, positionInChapter = 20_000)
          }
      }
    val changed = before.copy(updatedAt = 2_000)
    server.enqueue(json(LibraryItemsResponse(results = listOf(changed), total = 1)))
    server.enqueue(json(BatchGetResponse(listOf(changed))))

    sync(
      changed,
      contentRepo,
      chapterRepo,
      listed = true,
    )

    assertEquals(20_000, current.positionInChapter)
  }

  @Test
  fun `a seek while the sync writes a batch of books keeps its place`() = runTest {
    val before = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")), updatedAt = 1_000)
    val chapters = before.chapters(account)!!
    var current = before.toBookContent(account, chapters, existing = null)
    val added = item(tracks = listOf(track(1, 0.0, 60.0, "b.mp3")), id = "added")
    val contentRepo =
      mockk<BookContentRepo> {
        coEvery { all() } answers { listOf(current) }
        coEvery { this@mockk.get(any()) } answers { current.takeIf { it.id == firstArg() } }
        coEvery { put(any<List<BookContent>>()) } answers
          {
            val written = firstArg<List<BookContent>>()
            if (written.any { it.id == account.bookId("added") }) {
              current = current.copy(status = BookCategory.CURRENT, positionInChapter = 20_000)
            }
            written.filter { it.id == current.id }.forEach { current = it }
          }
      }
    val chapterRepo =
      mockk<ChapterRepo>(relaxUnitFun = true) {
        coEvery { get(any<ChapterId>()) } answers { chapters.find { it.id == firstArg() } }
      }
    val changed = before.copy(updatedAt = 2_000)
    server.enqueue(json(LibraryItemsResponse(results = listOf(changed, added), total = 2)))
    server.enqueue(json(BatchGetResponse(listOf(changed, added))))

    sync(
      changed,
      contentRepo,
      chapterRepo,
      listed = true,
    )

    assertEquals(20_000, current.positionInChapter)
  }

  @Test
  fun `books that got through before the connection dropped are kept`() = runTest {
    assertEquals(50, booksKeptAfter(MockResponse.Builder().onResponseStart(CloseSocket()).build()))
  }

  @Test
  fun `books that got through before the server failed are kept`() = runTest {
    assertEquals(50, booksKeptAfter(MockResponse(code = 503)))
  }

  @Test
  fun `books with a track the server couldn't read don't keep the other books from showing`() =
    runTest {
      val written = mutableListOf<List<BookContent>>()
      val contentRepo = emptyContentRepo()
      coEvery { contentRepo.put(capture(written)) } returns Unit
      val track = track(1, 0.0, 60.0, "a.mp3")
      val withoutDuration = item(tracks = listOf(track.copy(duration = null)), id = "noDuration")
      val withoutIno = item(tracks = listOf(track), id = "noIno", audioFiles = emptyList())

      syncLargeLibrary(contentRepo, items(118) + withoutDuration + withoutIno)

      assertEquals(118, written.sumOf { it.size })
    }

  @Test
  fun `a book whose changed version has a track without a duration stays as it was`() = runTest {
    val before = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")), updatedAt = 1_000)
    val stored = before.toBookContent(account, before.chapters(account)!!, existing = null)
    val contentRepo = contentRepo(stored)
    val changed =
      before.copy(
        updatedAt = 2_000,
        media = before.media.copy(tracks = before.media.tracks!!.map { it.copy(duration = null) }),
      )
    server.enqueue(json(LibraryItemsResponse(results = listOf(changed), total = 1)))
    server.enqueue(json(BatchGetResponse(listOf(changed))))

    sync(changed, contentRepo, chapterRepo(before.chapters(account)!!), listed = true)

    coVerify(exactly = 0) { contentRepo.put(match<List<BookContent>> { it.isNotEmpty() }) }
  }

  private suspend fun booksKeptAfter(failure: MockResponse): Int {
    val written = mutableListOf<List<BookContent>>()
    val contentRepo = emptyContentRepo()
    coEvery { contentRepo.put(capture(written)) } returns Unit

    val sync = runCatching { syncLargeLibrary(contentRepo, items(120), failure = failure) }

    assertTrue(sync.isFailure)
    return written.sumOf { it.size }
  }

  // mirror: writes like [BookRepositoryImpl.updateBooks], which reads each book again under
  // its lock
  private fun bookRepository(contentRepo: BookContentRepo): BookRepository {
    val bookRepository = mockk<BookRepository>()
    coEvery { bookRepository.updateBooks(any(), any()) } coAnswers
      {
        val update = secondArg<(BookContent) -> BookContent>()
        contentRepo.put(firstArg<Set<BookId>>().mapNotNull { contentRepo.get(it)?.let(update) })
      }
    return bookRepository
  }

  private fun emptyContentRepo(): BookContentRepo {
    val contentRepo = mockk<BookContentRepo>(relaxUnitFun = true)
    coEvery { contentRepo.all() } returns emptyList()
    coEvery { contentRepo.get(any()) } returns null
    return contentRepo
  }

  private fun items(count: Int) =
    List(count) { item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3")), id = "item$it") }

  private suspend fun syncLargeLibrary(
    contentRepo: BookContentRepo,
    items: List<AbsLibraryItem>,
    failure: MockResponse? = null,
    libraries: () -> LibrariesResponse = { LibrariesResponse(emptyList()) },
  ) {
    val itemsById = items.associateBy { it.id }
    var batches = 0
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          val path = request.url.encodedPath
          return when {
            path.endsWith("/items") && request.method == "GET" -> {
              val page = request.url.queryParameter("page")!!.toInt()
              val limit = request.url.queryParameter("limit")!!.toInt()
              json(
                LibraryItemsResponse(
                  results = items.drop(page * limit).take(limit),
                  total = items.size,
                ),
              )
            }
            path == "/api/items/batch/get" && failure != null && ++batches > 1 -> failure
            path == "/api/items/batch/get" -> {
              val ids =
                audiobookshelfJson
                  .decodeFromString<BatchGetRequest>(request.body!!.utf8())
                  .libraryItemIds
              json(BatchGetResponse(ids.map(itemsById::getValue)))
            }
            path == "/api/libraries" -> json(libraries())
            else -> MockResponse(code = 404)
          }
        }
      }
    LibrarySync(
        http = AudiobookshelfHttp(accountStore, OkHttpClient()),
        contentRepo = contentRepo,
        bookRepository = bookRepository(contentRepo),
        chapterRepo = mockk(relaxUnitFun = true),
        fileChanges = mockk(),
        accountStore = accountStore,
        playback = mockk(),
      )
      .sync(accountStore.data.first()!!, mutableMapOf(), emptySet())
  }

  private fun chapterRepo(chapters: List<Chapter>) =
    mockk<ChapterRepo>(relaxUnitFun = true) {
      coEvery { get(any<ChapterId>()) } answers { chapters.find { it.id == firstArg() } }
    }

  private fun contentRepo(stored: BookContent) =
    mockk<BookContentRepo>(relaxUnitFun = true) {
      coEvery { all() } returns listOf(stored)
      coEvery { get(stored.id) } returns stored
    }

  private suspend fun sync(
    item: AbsLibraryItem,
    contentRepo: BookContentRepo,
    chapterRepo: ChapterRepo,
    fileChanges: FileChangeRepo = mockk(),
    listed: Boolean = false,
  ) {
    if (!listed) server.enqueue(json(LibraryItemsResponse(results = listOf(item), total = 1)))
    server.enqueue(
      json(
        LibrariesResponse(listOf(AbsLibrary(id = "library", name = "Kids", mediaType = "book"))),
      ),
    )
    librarySync(contentRepo, chapterRepo, fileChanges)
      .sync(accountStore.data.first()!!, mutableMapOf(), emptySet())
  }

  private fun librarySync(
    contentRepo: BookContentRepo,
    chapterRepo: ChapterRepo,
    fileChanges: FileChangeRepo,
  ) =
    LibrarySync(
      http = AudiobookshelfHttp(accountStore, OkHttpClient()),
      contentRepo = contentRepo,
      bookRepository = bookRepository(contentRepo),
      chapterRepo = chapterRepo,
      fileChanges = fileChanges,
      accountStore = accountStore,
      playback =
        FileChangePlayback { _, save ->
          if (save()) FileChangeResult.Saved else FileChangeResult.Rejected
        },
    )

  private inline fun <reified T> json(body: T) =
    MockResponse(code = 200, body = audiobookshelfJson.encodeToString(body))
}
