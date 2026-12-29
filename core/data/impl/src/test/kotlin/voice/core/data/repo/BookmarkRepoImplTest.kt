package voice.core.data.repo

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.runner.RunWith
import voice.core.data.BookId
import voice.core.data.Bookmark
import voice.core.data.ChapterId
import voice.core.data.repo.internals.AppDb

@RunWith(AndroidJUnit4::class)
class BookmarkRepoImplTest {

  private val db =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDb::class.java)
      .allowMainThreadQueries()
      .build()
  private val repo =
    BookmarkRepoImpl(
      db.bookmarkDao(),
      db,
      Clock.System,
      BookContentRepoImpl(db.bookContentDao()),
      ChapterRepoImpl(db.chapterDao()),
    )
  private val note =
    Bookmark(
      bookId = BookId("book"),
      chapterId = ChapterId("chapter"),
      title = "Note",
      time = 1500,
      addedAt = Instant.fromEpochMilliseconds(100),
      id = Bookmark.Id.random(),
    )

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun `a local edit uses the latest bookmark in the transaction`() = runTest {
    db.bookmarkDao().addBookmark(note)
    val moved = note.copy(bookId = BookId("other"), chapterId = ChapterId("new"), time = 3000)
    db.bookmarkDao().addBookmark(moved)

    repo.updateBookmark(note.id) {
      assertTrue(db.inTransaction())
      it.copy(title = "Edited")
    }

    assertEquals(moved.copy(title = "Edited"), db.bookmarkDao().get(note.id))
  }

  @Test
  fun `a local edit skips a deleted bookmark`() = runTest {
    db.bookmarkDao().addBookmark(note)
    repo.deleteBookmark(note.id)

    repo.updateBookmark(note.id) { error("The bookmark was deleted") }

    assertNull(db.bookmarkDao().get(note.id))
  }

  @Test
  fun `a local edit cannot replace another bookmark`() = runTest {
    val other = note.copy(id = Bookmark.Id.random(), title = "Other")
    db.bookmarkDao().addBookmark(note)
    db.bookmarkDao().addBookmark(other)

    assertFailsWith<IllegalArgumentException> {
      repo.updateBookmark(note.id) { it.copy(id = other.id) }
    }
    assertEquals(other, db.bookmarkDao().get(other.id))
  }

  @Test
  fun `only the expected bookmark can change or disappear`() = runTest {
    val edited = note.copy(kind = Bookmark.Kind.Quote)

    assertTrue(repo.replaceBookmark(null, note))
    assertTrue(repo.replaceBookmark(note, edited))
    assertFalse(repo.replaceBookmark(null, note))
    assertFalse(repo.replaceBookmark(note, note.copy(title = "Remote")))
    assertFalse(repo.replaceBookmark(note, null))
    assertEquals(listOf(edited), db.bookmarkDao().all())
    assertTrue(repo.replaceBookmark(edited, null))
    assertFalse(repo.replaceBookmark(edited, note))
    assertEquals(emptyList(), db.bookmarkDao().all())
  }
}
