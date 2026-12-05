package voice.core.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.PrimaryKey
import java.io.File
import kotlin.time.Instant

@Entity(tableName = "content2")
public data class BookContent(
  @PrimaryKey val id: BookId,
  val playbackSpeed: Float,
  val skipSilence: Boolean,
  val isActive: Boolean,
  val lastPlayedAt: Instant,
  val addedAt: Instant,
  val chapters: List<ChapterId>,
  val currentChapter: ChapterId,
  val positionInChapter: Long,
  @ColumnInfo(defaultValue = "0") val gain: Float,
  @Embedded val metadata: BookMetadata,
  // null for books on the device, and for server books until the next sync
  val serverLibraryId: String? = null,
  // only set when the listener marked the book as completed, not when playback reached its end
  val markedCompletedAt: Instant? = null,
  @ColumnInfo(defaultValue = "0") val startedBeforeMark: Boolean = false,
) {

  @Ignore val currentChapterIndex: Int = chapters.indexOf(currentChapter)

  init {
    require(currentChapter in chapters && positionInChapter >= 0) {
      "Invalid data: chapter $currentChapterIndex of ${chapters.size}, position $positionInChapter"
    }
  }
}

public data class BookMetadata(
  val name: String,
  val author: String?,
  val album: String?,
  val title: String?,
  val genre: String?,
  val narrator: String?,
  val series: String?,
  val part: String?,
  val cover: File?,
  // null for books on a server, and for books from before it was stored, which the scan reads again
  @ColumnInfo(name = "metadataFileLastModified") val fileLastModified: Instant?,
  // back to false when the scan reads a changed first file again, so it looks for a cover once more
  @ColumnInfo(defaultValue = "0") val noEmbeddedCover: Boolean = false,
)
