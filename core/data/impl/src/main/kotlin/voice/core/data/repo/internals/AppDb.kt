package voice.core.data.repo.internals

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import voice.core.data.BookContent
import voice.core.data.Bookmark
import voice.core.data.Chapter
import voice.core.data.CustomMetadata
import voice.core.data.ListeningEvent
import voice.core.data.ListeningSession
import voice.core.data.ListeningTally
import voice.core.data.RecentBookSearch
import voice.core.data.ServerListeningSession
import voice.core.data.repo.internals.dao.BookContentDao
import voice.core.data.repo.internals.dao.BookmarkDao
import voice.core.data.repo.internals.dao.ChapterDao
import voice.core.data.repo.internals.dao.CustomMetadataDao
import voice.core.data.repo.internals.dao.ListeningEventDao
import voice.core.data.repo.internals.dao.ListeningSessionDao
import voice.core.data.repo.internals.dao.ListeningTallyDao
import voice.core.data.repo.internals.dao.RecentBookSearchDao
import voice.core.data.repo.internals.migrations.Migration56
import voice.core.data.repo.internals.migrations.Migration62
import voice.core.data.repo.internals.migrations.Migration64
import voice.core.data.repo.internals.migrations.Migration66
import voice.core.data.repo.internals.migrations.Migration73

@Database(
  entities =
    [
      Chapter::class,
      BookContent::class,
      Bookmark::class,
      RecentBookSearch::class,
      ListeningEvent::class,
      ListeningSession::class,
      ServerListeningSession::class,
      ListeningTally::class,
      CustomMetadata::class,
    ],
  version = AppDb.VERSION,
  autoMigrations =
    [
      AutoMigration(from = 56, to = 57, spec = Migration56::class),
      AutoMigration(from = 57, to = 58),
      AutoMigration(from = 58, to = 59),
      AutoMigration(from = 59, to = 60),
      AutoMigration(from = 60, to = 61),
      AutoMigration(from = 62, to = 63, spec = Migration62::class),
      AutoMigration(from = 64, to = 65, spec = Migration64::class),
      AutoMigration(from = 66, to = 67, spec = Migration66::class),
      AutoMigration(from = 68, to = 69),
      AutoMigration(from = 69, to = 70),
      AutoMigration(from = 70, to = 71),
      AutoMigration(from = 71, to = 72),
      AutoMigration(from = 72, to = 73),
      AutoMigration(from = 73, to = 74, spec = Migration73::class),
    ],
)
@TypeConverters(Converters::class)
public abstract class AppDb : RoomDatabase() {

  public abstract fun chapterDao(): ChapterDao

  public abstract fun bookContentDao(): BookContentDao

  public abstract fun bookmarkDao(): BookmarkDao

  public abstract fun customMetadataDao(): CustomMetadataDao

  public abstract fun recentBookSearchDao(): RecentBookSearchDao

  public abstract fun listeningEventDao(): ListeningEventDao

  public abstract fun listeningSessionDao(): ListeningSessionDao

  public abstract fun listeningTallyDao(): ListeningTallyDao

  internal companion object {
    const val VERSION = 74
    const val DATABASE_NAME = "autoBookDB"

    // compat: the last app with an older database shipped in September 2022
    const val OLDEST_MIGRATED_VERSION = 56
  }
}
