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
import voice.core.data.repo.internals.mapRows

@RunWith(AndroidJUnit4::class)
class Migration72to73Test {

  @Rule
  @JvmField
  val helper =
    MigrationTestHelper(
      InstrumentationRegistry.getInstrumentation(),
      AppDb::class.java,
    )

  @Test
  fun `local listening stays and server history starts empty`() {
    val dbName = "testDb"
    helper.createDatabase(dbName, 72).use { db ->
      db.execSQL(
        "INSERT INTO listening_session VALUES ('dune', 0, 1000, 1000, 1000, 0, 0, 1)",
      )
    }

    val migrated = helper.runMigrationsAndValidate(dbName, 73, true, *allMigrations())

    assertEquals(
      listOf(1000L),
      migrated.query("SELECT listenedMillis FROM listening_session").mapRows {
        getLong("listenedMillis")
      },
    )
    assertEquals(0, migrated.query("SELECT * FROM server_listening_session").use { it.count })
  }
}
