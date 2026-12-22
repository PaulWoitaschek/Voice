package voice.core.foldersync

import android.net.Uri
import kotlin.math.abs
import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.isIn
import voice.core.data.legacyCategory
import voice.core.data.syncKey
import voice.core.playback.RemotePosition

internal data class KeyedBook(
  val key: String,
  val book: Book,
)

internal fun List<Book>.keyedIn(folder: Uri): List<KeyedBook> {
  return mapNotNull { book ->
    if (!book.id.isIn(folder)) return@mapNotNull null
    book.chapters.syncKey()?.let { KeyedBook(it, book) }
  }
}

internal fun Book.positionFrom(remote: SyncedPlace): RemotePosition? {
  if (remote.playedAt <= content.lastPlayedAt.toEpochMilliseconds()) return null
  val chapter = chapters.getOrNull(remote.file) ?: return null
  val position = remote.position.coerceIn(0, chapter.duration)
  val status = remote.status ?: legacyCategory(chapter.id, position)
  if (status == BookCategory.NOT_STARTED && (remote.file != 0 || position != 0L)) return null
  val samePlace =
    status == content.status &&
      chapter.id == content.currentChapter &&
      abs(position - content.positionInChapter) <= SAME_PLACE_MS
  if (samePlace) return null
  return RemotePosition(
    book = this,
    chapterId = chapter.id,
    positionInChapter = position,
    playedAt = Instant.fromEpochMilliseconds(remote.playedAt),
    status = status,
  )
}

private const val SAME_PLACE_MS = 1500
