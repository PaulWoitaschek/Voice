package voice.core.data.repo

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
  private val repo = BookmarkRepoImpl(db.bookmarkDao(), db, Clock.System)

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun `only the expected bookmark can change or disappear`() = runTest {
    val note =
      Bookmark(
        bookId = BookId("book"),
        chapterId = ChapterId("chapter"),
        title = "Note",
        time = 1500,
        addedAt = Instant.fromEpochMilliseconds(100),
        id = Bookmark.Id.random(),
      )
    val edited = note.copy(kind = Bookmark.Kind.Quote)

    assertTrue(repo.replaceBookmark(null, note))
    assertTrue(repo.replaceBookmark(note, edited))
    assertFalse(repo.replaceBookmark(null, note))
    assertFalse(repo.replaceBookmark(note, null))
    assertEquals(listOf(edited), db.bookmarkDao().all())
    assertTrue(repo.replaceBookmark(edited, null))
    assertFalse(repo.replaceBookmark(edited, note))
    assertEquals(emptyList(), db.bookmarkDao().all())
  }
}
