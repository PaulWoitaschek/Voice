package voice.core.data.repo.internals.internals.migrations

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import voice.core.data.repo.internals.AppDb
import voice.core.data.repo.internals.allMigrations
import voice.core.data.repo.internals.getLong
import voice.core.data.repo.internals.getString
import voice.core.data.repo.internals.mapRows

@RunWith(AndroidJUnit4::class)
class Migration73to74Test {

  @Rule
  @JvmField
  val helper =
    MigrationTestHelper(
      InstrumentationRegistry.getInstrumentation(),
      AppDb::class.java,
    )

  @Test
  fun `books keep their categories and only current books keep positions`() {
    val name = "testDb"
    helper.createDatabase(name, 73).use { db ->
      db.execSQL(
        """INSERT INTO chapters2 (id, duration, fileLastModified, markData) VALUES
          ('a', 10000, '1970-01-01T00:00:00Z', '[]'),
          ('b', 2000, '1970-01-01T00:00:00Z', '[]')""",
      )
      fun insert(id: String, chapter: String, time: Long) {
        db.execSQL(
          """INSERT INTO content2 (id, playbackSpeed, skipSilence, isActive, lastPlayedAt,
            addedAt, chapters, currentChapter, positionInChapter, name)
            VALUES (?, 1, 0, 1, '1970-01-01T00:00:00Z', '1970-01-01T00:00:00Z',
              '["a","b"]', ?, ?, 'Book')""",
          arrayOf<Any>(id, chapter, time),
        )
      }
      insert("new", "a", 0)
      insert("started", "a", 1)
      insert("middle", "a", 6999)
      insert("near", "a", 7000)
      insert("end", "b", 2000)
      insert("unavailable", "a", 7000)
      db.execSQL(
        """UPDATE content2 SET chapters = '["a","missing"]', isActive = 0 WHERE id = 'unavailable'""",
      )
      insert("podcast://series/first", "a", 10000)
      insert("podcast://series/second", "b", 0)
    }

    val migrated = helper.runMigrationsAndValidate(name, 74, true, *allMigrations())

    assertEquals(
      mapOf(
        "new" to ("NOT_STARTED" to 0L),
        "started" to ("CURRENT" to 1L),
        "middle" to ("CURRENT" to 6999L),
        "near" to ("FINISHED" to 0L),
        "end" to ("FINISHED" to 0L),
        "unavailable" to ("CURRENT" to 7000L),
        "podcast://series/first" to ("CURRENT" to 10000L),
        "podcast://series/second" to ("FINISHED" to 0L),
      ),
      migrated
        .query("SELECT id, status, positionInChapter FROM content2")
        .mapRows { getString("id") to (getString("status") to getLong("positionInChapter")) }
        .toMap(),
    )
  }
}
