package voice.core.data.repo

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.runner.RunWith
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.repo.internals.AppDb

@RunWith(AndroidJUnit4::class)
class BookRepositoryImplTest {

  private val db =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDb::class.java)
      .allowMainThreadQueries()
      .build()
  private val contentRepo = BookContentRepoImpl(db.bookContentDao())
  private val customMetadataRepo = CustomMetadataRepoImpl(db.customMetadataDao())
  private val chapterRepo = ChapterRepoImpl(db.chapterDao())
  private val repo = BookRepositoryImpl(chapterRepo, contentRepo, customMetadataRepo)

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun `a name the files already have isn't kept, so the book follows its files`() = runTest {
    val content = content(name = "Dune", author = "Herbert")
    contentRepo.put(content)

    repo.updateCustomMetadata(content.id) { it.copy(name = "Dune", author = "Frank Herbert") }

    assertEquals(
      expected = CustomMetadata(content.id, author = "Frank Herbert"),
      actual = customMetadataRepo.get(content.id),
    )
  }

  @Test
  fun `a series the files already have isn't kept, so only the part is an edit`() = runTest {
    val content = content(name = "Dune", author = "Herbert", series = "Dune Chronicles", part = "1")
    contentRepo.put(content)

    repo.updateCustomMetadata(content.id) { it.copy(series = "Dune Chronicles", part = "2") }

    assertEquals(
      expected = CustomMetadata(content.id, part = "2"),
      actual = customMetadataRepo.get(content.id),
    )
  }

  @Test
  fun `a book that isn't in the library gets no edits`() = runTest {
    val id = BookId("dune")

    repo.updateCustomMetadata(id) { it.copy(name = "Dune Messiah") }

    assertEquals(expected = emptyList(), actual = db.customMetadataDao().all())
  }

  @Test
  fun `a book that didn't change isn't built again when another book plays`() = runTest {
    chapterRepo.put(chapter())
    val dune = content(name = "Dune", author = "Herbert")
    val emma = content(name = "Emma", author = "Austen")
    contentRepo.put(listOf(dune, emma))
    val before = repo.flow().first()

    repo.updateBook(emma.id) { it.copy(positionInChapter = 5) }

    val after = repo.flow().first()
    assertSame(
      expected = before.single { it.id == dune.id },
      actual = after.single { it.id == dune.id },
    )
    assertEquals(expected = 5, actual = after.single { it.id == emma.id }.content.positionInChapter)
  }

  @Test
  fun `a chapter that changed shows in its book`() = runTest {
    chapterRepo.put(chapter())
    val dune = content(name = "Dune", author = "Herbert")
    contentRepo.put(dune)
    repo.flow().first()

    chapterRepo.put(chapter().copy(duration = 2000))

    assertEquals(expected = 2000, actual = repo.flow().first().single().chapters.single().duration)
  }

  @Test
  fun `a new name shows in its book`() = runTest {
    chapterRepo.put(chapter())
    val dune = content(name = "Dune", author = "Herbert")
    contentRepo.put(dune)
    repo.flow().first()

    repo.updateCustomMetadata(dune.id) { it.copy(name = "Dune Messiah") }

    assertEquals(expected = "Dune Messiah", actual = repo.flow().first().single().name)
  }

  private fun chapter() =
    Chapter(
      id = ChapterId("chapter"),
      name = "chapter",
      duration = 1000,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      fileSize = 10,
      markData = emptyList(),
    )

  private fun content(
    name: String,
    author: String,
    series: String? = null,
    part: String? = null,
  ) =
    BookContent(
      id = BookId(name),
      playbackSpeed = 1F,
      skipSilence = false,
      isActive = true,
      lastPlayedAt = Instant.fromEpochMilliseconds(0),
      addedAt = Instant.fromEpochMilliseconds(0),
      chapters = listOf(ChapterId("chapter")),
      currentChapter = ChapterId("chapter"),
      positionInChapter = 0,
      gain = 0F,
      metadata =
        BookMetadata(
          name = name,
          author = author,
          album = null,
          title = null,
          genre = null,
          narrator = null,
          series = series,
          part = part,
          cover = null,
          fileLastModified = null,
        ),
    )
}
