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
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.BookRepository
import voice.core.data.repo.ChapterRepo
import voice.core.data.store.CurrentBookStore
import voice.core.playback.FileChangePlayback
import voice.core.playback.FileChangeResult
import voice.core.playback.PlayerController
import voice.core.settings.AudioSeriesStore
import voice.core.settings.StoredAudioSeries

class FreeBookLibraryTest {

  private val contentRepo = MemoryBookContentRepo()
  private val chapterRepo = mockk<ChapterRepo>(relaxUnitFun = true)
  private val downloads = mockk<ServerDownloads>(relaxUnitFun = true)
  private val playerController = mockk<PlayerController>(relaxUnitFun = true)
  private val currentBookStore =
    MemoryStore<BookId?>(null).let { CurrentBookStore(it.data, it::updateData) { true } }

  // mirror: writes like [BookRepositoryImpl.updateBooks]
  private val bookRepository =
    mockk<BookRepository> {
      coEvery { updateBook(any(), any()) } coAnswers
        {
          val update = secondArg<(BookContent) -> BookContent>()
          contentRepo.get(firstArg())?.let { contentRepo.put(update(it)) }
        }
    }
  private val series = MemoryStore(emptyMap<String, StoredAudioSeries>())
  private val seriesStore = AudioSeriesStore(series.data, series::updateData)
  private val clock =
    object : Clock {
      override fun now() = Instant.fromEpochMilliseconds(1_000_000)
    }
  private val library =
    FreeBookLibrary(
      contentRepo = contentRepo,
      chapterRepo = chapterRepo,
      fileChanges = MemoryFileChangeRepo(contentRepo, chapterRepo),
      bookRepository = bookRepository,
      downloads = downloads,
      currentBookStore = currentBookStore,
      playerController = playerController,
      playback =
        FileChangePlayback { _, save ->
          if (save()) FileChangeResult.Saved else FileChangeResult.Rejected
        },
      seriesStore = seriesStore,
      clock = clock,
    )

  private val first = url("1")
  private val second = url("2")
  private val wolf =
    FreeBookDetail(
      book =
        FreeBook(
          identifier = "wolf-359",
          title = "Wolf 359",
          author = "Kinda Evil Genius Productions",
          feedUrl = "https://host.test/feed",
          coverUrl = "cover",
        ),
      chapters =
        listOf(
          FreeBookChapter(url = first, name = "Episode 1", duration = 20.minutes, size = 9_000_000),
          FreeBookChapter(url = second, name = "Episode 2", duration = 30.minutes, size = 0),
        ),
    )
  private val wolfId = BookId("podcast://series/wolf-359")

  @Test
  fun `the first free book stays first after removal`() = runTest {
    val firstId = library.add(wolf)
    val later = library.add(wolf.copy(book = wolf.book.copy(identifier = "second")))
    contentRepo.put(contentRepo.get(later)!!.copy(addedAt = clock.now() + 1.minutes))
    library.remove(firstId)
    assertTrue(library.isFirstFreeBook(firstId))
    assertFalse(library.isFirstFreeBook(later))
  }

  @Test
  fun `adding a series saves its feed and starts at the first episode`() = runTest {
    val chapters = slot<List<Chapter>>()

    val id = library.add(wolf)

    assertEquals(wolfId, id)
    coVerify { chapterRepo.put(capture(chapters)) }
    assertEquals(
      listOf(
        Chapter(
          id = ChapterId(first),
          name = "Episode 1",
          duration = 1_200_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          fileSize = 9_000_000,
          markData = emptyList(),
        ),
        Chapter(
          id = ChapterId(second),
          name = "Episode 2",
          duration = 1_800_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          fileSize = 0,
          markData = emptyList(),
        ),
      ),
      chapters.captured,
    )
    val content = contentRepo.get(wolfId)!!
    assertTrue(content.isActive)
    assertEquals(listOf(ChapterId(first), ChapterId(second)), content.chapters)
    assertEquals(ChapterId(first), content.currentChapter)
    assertEquals(0, content.positionInChapter)
    assertEquals("Wolf 359", content.metadata.name)
    assertEquals("Kinda Evil Genius Productions", content.metadata.author)
    assertNull(content.serverLibraryId)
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

      val id = library.add(wolf)
      assertEquals(setOf(wolfId), awaitItem())

      library.remove(id)
      assertEquals(emptySet(), awaitItem())
    }
  }

  @Test
  fun `a library with only books from folders has no free book`() = runTest {
    val id = library.add(wolf)
    contentRepo.put(contentRepo.get(id)!!.copy(id = BookId("content://folder/wolf")))
    library.remove(id)

    assertFalse(library.hasBooks.first())
  }

  @Test
  fun `a library with a free book has one`() = runTest {
    val _ = library.add(wolf)

    assertTrue(library.hasBooks.first())
  }

  @Test
  fun `a book that is removed leaves the library with its download`() = runTest {
    val id = library.add(wolf)

    library.remove(id)

    assertFalse(contentRepo.get(id)!!.isActive)
    coVerify { downloads.remove(id) }
  }

  @Test
  fun `the book that plays stops when it is removed`() = runTest {
    val id = library.add(wolf)
    currentBookStore.selectPlaying(id)

    library.remove(id)

    assertNull(currentBookStore.data.first())
    verify { playerController.unload(id) }
  }

  @Test
  fun `another book keeps playing when a book is removed`() = runTest {
    val id = library.add(wolf)
    val other = BookId("content://folder/other")
    currentBookStore.selectPlaying(other)

    library.remove(id)

    assertEquals(other, currentBookStore.data.first())
  }

  @Test
  fun `undo brings a removed book back at its place`() = runTest {
    val id = library.add(wolf)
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
    val id = library.add(wolf)
    listenTo(id)
    val listened = contentRepo.get(id)!!
    library.remove(id)

    val _ = library.add(wolf.copy(book = wolf.book.copy(title = "Wolf 359 Remastered")))

    assertEquals(
      listened.copy(metadata = listened.metadata.copy(name = "Wolf 359 Remastered")),
      contentRepo.get(id),
    )
  }

  @Test
  fun `adding a finished series again offers new episodes at the previous end`() = runTest {
    val id = library.add(wolf.copy(chapters = wolf.chapters.take(1)))
    contentRepo.put(
      contentRepo.get(id)!!.copy(status = BookCategory.FINISHED, positionInChapter = 1_200_000),
    )
    library.remove(id)

    val _ = library.add(wolf)

    val stored = contentRepo.get(id)!!
    assertEquals(BookCategory.CURRENT, stored.status)
    assertEquals(stored.chapters[1], stored.currentChapter)
    assertEquals(0L, stored.positionInChapter)
  }

  @Test
  fun `a new series starts at the new first episode after a reorder`() = runTest {
    val id = library.add(wolf)
    library.remove(id)

    val _ = library.add(wolf.copy(chapters = wolf.chapters.reversed()))

    val stored = contentRepo.get(id)!!
    assertEquals(BookCategory.NOT_STARTED, stored.status)
    assertEquals(ChapterId(second), stored.currentChapter)
    assertEquals(0L, stored.positionInChapter)
  }

  @Test
  fun `adding a series again keeps changes made while its episodes load`() = runTest {
    val id = library.add(wolf)
    library.remove(id)
    coEvery { chapterRepo.put(any<List<Chapter>>()) } coAnswers { listenTo(id) }

    val _ = library.add(wolf)

    val book = contentRepo.get(id)!!
    assertEquals(ChapterId(second), book.currentChapter)
    assertEquals(90_000, book.positionInChapter)
    assertEquals(1.5F, book.playbackSpeed)
  }

  @Test
  fun `a removed book whose chapter is gone starts again when it is added again`() = runTest {
    val id = library.add(wolf)
    listenTo(id)
    library.remove(id)

    val _ = library.add(wolf.copy(chapters = wolf.chapters.take(1)))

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
        fileChanges = mockk(),
        playback = mockk(),
        bookRepository = bookRepository,
        downloads = downloads,
        currentBookStore = currentBookStore,
        playerController = playerController,
        seriesStore = seriesStore,
        clock = clock,
      )

    val _ = library.add(wolf)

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
          status = BookCategory.CURRENT,
          playbackSpeed = 1.5F,
          lastPlayedAt = Instant.fromEpochMilliseconds(5_000),
        ),
    )
  }
}
