package voice.core.data.repo.internals.migrations

import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.legacyCategory
import voice.core.data.repo.internals.Converters
import voice.core.data.repo.internals.getLong
import voice.core.data.repo.internals.getString
import voice.core.data.repo.internals.mapRows

internal class Migration73 : AutoMigrationSpec {

  override fun onPostMigrate(db: SupportSQLiteDatabase) {
    val durations = buildMap {
      db.query("SELECT id, duration FROM chapters2").use { rows ->
        while (rows.moveToNext()) put(ChapterId(rows.getString(0)), rows.getLong(1))
      }
    }
    val converters = Converters()
    val books =
      db.query("SELECT id, chapters, currentChapter, positionInChapter FROM content2").mapRows {
        val id = getString("id")
        val files = converters.toChapterList(getString("chapters"))
        val current = ChapterId(getString("currentChapter"))
        val time = getLong("positionInChapter")
        val status =
          when {
            time == 0L && current == files.firstOrNull() -> BookCategory.NOT_STARTED
            current !in files || files.any { it !in durations } -> BookCategory.CURRENT
            else -> {
              val position =
                files.takeWhile { it != current }.sumOf { durations.getValue(it) } + time
              BookId(id)
                .legacyCategory(
                  position,
                  files.sumOf { durations.getValue(it) },
                  current == files.last(),
                )
            }
          }
        Triple(id, status, files.lastOrNull())
      }
    for ((id, status, last) in books) {
      when (status) {
        BookCategory.NOT_STARTED -> Unit
        BookCategory.CURRENT ->
          db.execSQL("UPDATE content2 SET status = ? WHERE id = ?", arrayOf(status.name, id))
        BookCategory.FINISHED ->
          db.execSQL(
            "UPDATE content2 SET status = ?, currentChapter = ?, positionInChapter = 0 WHERE id = ?",
            arrayOf(status.name, requireNotNull(last).value, id),
          )
      }
    }
  }
}
