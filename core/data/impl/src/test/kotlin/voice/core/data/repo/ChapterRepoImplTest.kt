package voice.core.data.repo

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.runner.RunWith
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.repo.internals.AppDb

@RunWith(AndroidJUnit4::class)
class ChapterRepoImplTest {

  private val db =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDb::class.java)
      .allowMainThreadQueries()
      .build()

  @After
  fun tearDown() {
    db.close()
  }

  private fun chapter(id: String) =
    Chapter(
      id = ChapterId(id),
      name = id,
      duration = 1000,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      fileSize = 10,
      markData = emptyList(),
    )

  @Test
  fun `chapters are read in the order they are asked for`() = runTest {
    val repo = ChapterRepoImpl(db.chapterDao())
    val first = chapter("1")
    val second = chapter("2")
    db.chapterDao().insertAll(listOf(first, second))

    val chapters = repo.get(listOf(second.id, ChapterId("missing"), first.id))

    assertEquals(expected = listOf(second, first), actual = chapters)
  }

  @Test
  fun `a chapter is read from the database only once`() = runTest {
    val repo = ChapterRepoImpl(db.chapterDao())
    val chapter = chapter("1")
    db.chapterDao().insertAll(listOf(chapter))
    assertEquals(expected = chapter, actual = repo.get(chapter.id))

    db.chapterDao().insertAll(listOf(chapter.copy(name = "changed")))

    assertEquals(expected = chapter, actual = repo.get(chapter.id))
  }

  @Test
  fun `a missing chapter is read from the database only once`() = runTest {
    val repo = ChapterRepoImpl(db.chapterDao())
    val chapter = chapter("1")
    assertEquals(expected = null, actual = repo.get(chapter.id))

    db.chapterDao().insertAll(listOf(chapter))

    assertEquals(expected = null, actual = repo.get(chapter.id))
  }

  @Test
  fun `a put chapter replaces the cached one`() = runTest {
    val repo = ChapterRepoImpl(db.chapterDao())
    val chapter = chapter("1")
    assertEquals(expected = null, actual = repo.get(chapter.id))

    repo.put(chapter)

    assertEquals(expected = chapter, actual = repo.get(chapter.id))
  }
}
