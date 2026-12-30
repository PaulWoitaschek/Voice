package voice.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Entity(tableName = "bookmark2")
public data class Bookmark(
  val bookId: BookId,
  val chapterId: ChapterId,
  val title: String?,
  val time: Long,
  val addedAt: Instant,
  @PrimaryKey val id: Id,
  @ColumnInfo(defaultValue = "Note") val kind: Kind = Kind.Note,
) {

  public data class Id(val value: Uuid) {
    public companion object {
      public fun random(): Id = Id(Uuid.random())
    }
  }

  public enum class Kind {
    Note,
    Favorite,
    Quote,
    Revisit,
  }
}

public fun List<Chapter>.isBookmarkTimeTaken(
  bookmark: Bookmark,
  bookmarks: List<Bookmark>,
): Boolean {
  if (!bookmark.bookId.isRemote) return false
  val targetSecond = positionInBook(bookmark.chapterId, bookmark.time)?.div(1000) ?: return false
  return bookmarks.any {
    it.id != bookmark.id &&
      it.bookId == bookmark.bookId &&
      positionInBook(it.chapterId, it.time)?.div(1000) == targetSecond
  }
}
