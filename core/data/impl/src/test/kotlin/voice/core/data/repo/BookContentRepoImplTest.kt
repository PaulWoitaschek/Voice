package voice.core.data.repo

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.runner.RunWith
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.ChapterId
import voice.core.data.MAX_CHAPTER_IDS_BYTES
import voice.core.data.fitIntoOneBook
import voice.core.data.repo.internals.AppDb
import voice.core.data.repo.internals.Converters

@RunWith(AndroidJUnit4::class)
class BookContentRepoImplTest {

  private val db =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDb::class.java)
      .allowMainThreadQueries()
      .build()
  private val repo = BookContentRepoImpl(db.bookContentDao())

  @After
  fun tearDown() {
    db.close()
  }

  private fun content(
    name: String,
    chapters: List<ChapterId> = listOf(ChapterId("chapter")),
  ) =
    BookContent(
      id = BookId(name),
      playbackSpeed = 1F,
      skipSilence = false,
      isActive = true,
      lastPlayedAt = Instant.fromEpochMilliseconds(0),
      addedAt = Instant.fromEpochMilliseconds(0),
      chapters = chapters,
      currentChapter = chapters.first(),
      positionInChapter = 0,
      status = BookCategory.NOT_STARTED,
      gain = 0F,
      metadata =
        BookMetadata(
          name = name,
          author = null,
          album = null,
          title = null,
          genre = null,
          narrator = null,
          series = null,
          part = null,
          cover = null,
          fileLastModified = null,
        ),
    )

  @Test
  fun `a book with as many chapters as fit into one book can be read back`() = runTest {
    val folder =
      "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks" +
        "/document/primary%3AAudiobooks%2FA%20very%20long%20book"
    val chapterId = { index: Int ->
      ChapterId("$folder%2FChapter%20${index.toString().padStart(5, '0')}.mp3")
    }
    val idBytes = chapterId(0).value.length + 3
    val chapters = List((MAX_CHAPTER_IDS_BYTES - 1) / idBytes, chapterId)
    assertTrue(chapters.fitIntoOneBook())
    assertFalse((chapters + chapterId(chapters.size)).fitIntoOneBook())
    assertTrue(Converters().fromChapterList(chapters).length > MAX_CHAPTER_IDS_BYTES - idBytes)

    val book = content(name = "A very long book", chapters = chapters)
    repo.put(book)

    assertEquals(listOf(book), BookContentRepoImpl(db.bookContentDao()).all())
  }

  @Test
  fun `a folder scan keeps the streamed books and takes the other books it didn't find`() =
    runTest {
      val found = content(name = "content://folder/found")
      val gone = content(name = "content://folder/gone")
      val serverBook = content(name = "abs://item/dune")
      val freeBook = content(name = "podcast://series/emma")
      val removedFreeBook = content(name = "podcast://series/removed").copy(isActive = false)
      repo.put(listOf(found, gone, serverBook, freeBook, removedFreeBook))

      repo.setAllInactiveExcept(listOf(found.id))

      assertEquals(
        mapOf(
          found.id to true,
          gone.id to false,
          serverBook.id to true,
          freeBook.id to true,
          removedFreeBook.id to false,
        ),
        BookContentRepoImpl(db.bookContentDao()).all().associate { it.id to it.isActive },
      )
    }

  @Test
  fun `books written together update the library once`() = runTest {
    val stored = content(name = "Stored")
    repo.put(stored)
    val changed = stored.copy(positionInChapter = 10)
    val added = content(name = "Added")

    repo.flow().test {
      assertEquals(listOf(stored), awaitItem())

      repo.put(listOf(changed, added))

      assertEquals(listOf(changed, added), awaitItem())
      expectNoEvents()
    }
    assertEquals(setOf(changed, added), BookContentRepoImpl(db.bookContentDao()).all().toSet())
  }
}
