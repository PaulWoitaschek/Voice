package voice.core.data.repo.internals.internals.migrations

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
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
class Migration71to72Test {

  @Rule
  @JvmField
  val helper =
    MigrationTestHelper(
      InstrumentationRegistry.getInstrumentation(),
      AppDb::class.java,
    )

  @Test
  fun `chapters stay, with no scan version so the next scan reads them again`() {
    val dbName = "testDb"
    helper.createDatabase(dbName, 71).use { db ->
      db.insert(
        "chapters2",
        SQLiteDatabase.CONFLICT_FAIL,
        ContentValues().apply {
          put("id", "dune/1.m4b")
          put("name", "Dune")
          put("duration", 1000L)
          put("fileLastModified", "1970-01-01T00:00:00Z")
          put("fileSize", 10L)
          put("markData", "[]")
        },
      )
    }

    val migrated = helper.runMigrationsAndValidate(dbName, 72, true, *allMigrations())

    assertEquals(
      expected = listOf(listOf("dune/1.m4b", "Dune", 0L)),
      actual =
        migrated.query("SELECT * FROM chapters2").mapRows {
          listOf(getString("id"), getString("name"), getLong("scanVersion"))
        },
    )
  }
}
