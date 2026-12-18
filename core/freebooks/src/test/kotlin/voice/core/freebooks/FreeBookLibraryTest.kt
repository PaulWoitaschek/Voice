package voice.core.freebooks

import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.ServerDownloads
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ChapterRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.PlayerController

class FreeBookLibraryTest {

  private val contentRepo = MemoryBookContentRepo()
  private val chapterRepo = mockk<ChapterRepo>(relaxUnitFun = true)
  private val downloads = mockk<ServerDownloads>(relaxUnitFun = true)
  private val playerController = mockk<PlayerController>(relaxUnitFun = true)
  private val currentBookStore = CurrentBookStore(MemoryDataStore<BookId?>(null))

  // mirror: writes like [BookRepositoryImpl.updateBooks]
  private val bookRepository =
    mockk<BookRepository> {
      coEvery { updateBook(any(), any()) } coAnswers
        {
          val update = secondArg<(BookContent) -> BookContent>()
          contentRepo.get(firstArg())?.let { contentRepo.put(update(it)) }
        }
    }
  private val seriesStore = AudioSeriesStore(MemoryDataStore(emptyMap<String, StoredAudioSeries>()))
  private val clock =
    object : Clock {
      override fun now() = Instant.fromEpochMilliseconds(1_000_000)
    }
  private val library =
    FreeBookLibrary(
      contentRepo = contentRepo,
      chapterRepo = chapterRepo,
      bookmarkRepo = mockk(),
      bookRepository = bookRepository,
      downloads = downloads,
      currentBookStore = currentBookStore,
      playerController = playerController,
      seriesStore = seriesStore,
      clock = clock,
    )

  private val first = "https://archive.org/download/emma_librivox/emma_01_64kb.mp3"
  private val second = "https://archive.org/download/emma_librivox/emma_02_64kb.mp3"
  private val emma =
    FreeBookDetail(
      book = FreeBook(identifier = "emma_librivox", title = "Emma", author = "Jane Austen"),
      chapters =
        listOf(
          FreeBookChapter(url = first, name = "Chapter 1", duration = 20.minutes, size = 9_000_000),
          FreeBookChapter(url = second, name = "Chapter 2", duration = 30.minutes, size = 0),
        ),
    )
  private val emmaId = BookId("librivox://item/emma_librivox")

  @Test
  fun `the first free book stays first after removal`() = runTest {
    val firstId = library.add(emma)
    val later = library.add(emma.copy(book = emma.book.copy(identifier = "second")))
    contentRepo.put(contentRepo.get(later)!!.copy(addedAt = clock.now() + 1.minutes))
    library.remove(firstId)
    assertTrue(library.isFirstFreeBook(firstId))
    assertFalse(library.isFirstFreeBook(later))
  }

  @Test
  fun `a book that is added is in the library with its chapters, at the start`() = runTest {
    val chapters = slot<List<Chapter>>()

    val id = library.add(emma)

    assertEquals(emmaId, id)
    coVerify { chapterRepo.put(capture(chapters)) }
    assertEquals(
      listOf(
        Chapter(
          id = ChapterId(first),
          name = "Chapter 1",
          duration = 1_200_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          fileSize = 9_000_000,
          markData = emptyList(),
        ),
        Chapter(
          id = ChapterId(second),
          name = "Chapter 2",
          duration = 1_800_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          fileSize = 0,
          markData = emptyList(),
        ),
      ),
      chapters.captured,
    )
    val content = contentRepo.get(emmaId)!!
    assertTrue(content.isActive)
    assertEquals(listOf(ChapterId(first), ChapterId(second)), content.chapters)
    assertEquals(ChapterId(first), content.currentChapter)
    assertEquals(0, content.positionInChapter)
    assertEquals("Emma", content.metadata.name)
    assertEquals("Jane Austen", content.metadata.author)
    assertNull(content.serverLibraryId)
  }

  @Test
  fun `the sheet, from the library, add to library, the series is a book with its episodes as chapters`() =
    runTest {
      val wolf =
        FreeBookDetail(
          book =
            FreeBook(
              identifier = "wolf-359",
              title = "Wolf 359",
              author = "Kinda Evil Genius Productions",
              series = AudioSeriesSource(feedUrl = "https://host.test/feed", coverUrl = "cover"),
            ),
          chapters =
            listOf(
              FreeBookChapter(url = first, name = "Episode 1", duration = 20.minutes, size = 0),
              FreeBookChapter(url = second, name = "Episode 2", duration = 30.minutes, size = 0),
            ),
        )

      val id = library.add(wolf)

      assertEquals(BookId("podcast://series/wolf-359"), id)
      val content = contentRepo.get(id)!!
      assertTrue(content.isActive)
      assertEquals(listOf(ChapterId(first), ChapterId(second)), content.chapters)
      assertEquals(ChapterId(first), content.currentChapter)
      assertEquals("Wolf 359", content.metadata.name)
      assertEquals(setOf(id), library.ids.first())
      assertEquals(
        mapOf("wolf-359" to StoredAudioSeries("https://host.test/feed", "cover", 1_000_000)),
        seriesStore.data.first(),
      )
    }

  @Test
  fun `the library tells which books it has`() = runTest {
    library.ids.test {
      assertEquals(emptySet(), awaitItem())

      val id = library.add(emma)
      assertEquals(setOf(emmaId), awaitItem())

      library.remove(id)
      assertEquals(emptySet(), awaitItem())
    }
  }

  @Test
  fun `a library with only books from folders has no free book`() = runTest {
    val id = library.add(emma)
    contentRepo.put(contentRepo.get(id)!!.copy(id = BookId("content://folder/emma")))
    library.remove(id)

    assertFalse(library.hasBooks.first())
  }

  @Test
  fun `a library with a free book has one`() = runTest {
    val _ = library.add(emma)

    assertTrue(library.hasBooks.first())
  }

  @Test
  fun `a book that is removed leaves the library with its download`() = runTest {
    val id = library.add(emma)

    library.remove(id)

    assertFalse(contentRepo.get(id)!!.isActive)
    coVerify { downloads.remove(id) }
  }

  @Test
  fun `the book that plays stops when it is removed`() = runTest {
    val id = library.add(emma)
    currentBookStore.updateData { id }

    library.remove(id)

    assertNull(currentBookStore.data.first())
    verify { playerController.unload(id) }
  }

  @Test
  fun `another book keeps playing when a book is removed`() = runTest {
    val id = library.add(emma)
    val other = BookId("content://folder/other")
    currentBookStore.updateData { other }

    library.remove(id)

    assertEquals(other, currentBookStore.data.first())
  }

  @Test
  fun `undo brings a removed book back at its place`() = runTest {
    val id = library.add(emma)
    listenTo(id)
    library.remove(id)

    library.restore(id)

    val content = contentRepo.get(id)!!
    assertTrue(content.isActive)
    assertEquals(ChapterId(second), content.currentChapter)
    assertEquals(90_000, content.positionInChapter)
    coVerify(exactly = 0) { downloads.download(any()) }
  }

  @Test
  fun `a removed book that is added again keeps its place`() = runTest {
    val id = library.add(emma)
    listenTo(id)
    val listened = contentRepo.get(id)!!
    library.remove(id)

    val _ = library.add(emma.copy(book = emma.book.copy(title = "Emma (Version 2)")))

    assertEquals(
      listened.copy(metadata = listened.metadata.copy(name = "Emma (Version 2)")),
      contentRepo.get(id),
    )
  }

  @Test
  fun `a removed book whose chapter is gone starts again when it is added again`() = runTest {
    val id = library.add(emma)
    listenTo(id)
    library.remove(id)

    val _ = library.add(emma.copy(chapters = emma.chapters.take(1)))

    val content = contentRepo.get(id)!!
    assertEquals(ChapterId(first), content.currentChapter)
    assertEquals(0, content.positionInChapter)
  }

  @Test
  fun `the chapters are stored before the book`() = runTest {
    val contentRepo = mockk<BookContentRepo>(relaxUnitFun = true)
    coEvery { contentRepo.get(any()) } returns null
    coEvery { contentRepo.flow() } returns this@FreeBookLibraryTest.contentRepo.flow()
    val library =
      FreeBookLibrary(
        contentRepo = contentRepo,
        chapterRepo = chapterRepo,
        bookmarkRepo = mockk(),
        bookRepository = bookRepository,
        downloads = downloads,
        currentBookStore = currentBookStore,
        playerController = playerController,
        seriesStore = seriesStore,
        clock = clock,
      )

    val _ = library.add(emma)

    coVerifyOrder {
      chapterRepo.put(any<List<Chapter>>())
      contentRepo.put(any<BookContent>())
    }
  }

  private suspend fun listenTo(id: BookId) {
    contentRepo.put(
      contentRepo
        .get(id)!!
        .copy(
          currentChapter = ChapterId(second),
          positionInChapter = 90_000,
          playbackSpeed = 1.5F,
          lastPlayedAt = Instant.fromEpochMilliseconds(5_000),
        ),
    )
  }
}
