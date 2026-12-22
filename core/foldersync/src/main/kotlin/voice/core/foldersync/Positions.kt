package voice.core.foldersync

import android.net.Uri
import kotlin.math.abs
import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookPosition
import voice.core.data.ReadingProgress
import voice.core.data.isIn
import voice.core.data.legacyCategory
import voice.core.data.progress
import voice.core.data.progressAt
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
  if (remote.file !in chapters.indices) return null
  val progress =
    when (remote.status) {
      BookCategory.FINISHED -> ReadingProgress.Finished
      BookCategory.NOT_STARTED -> {
        if (remote.file != 0 || remote.position != 0L) return null
        ReadingProgress.NotStarted
      }
      BookCategory.CURRENT,
      null -> {
        val file = chapters[remote.file]
        val time = remote.position.coerceIn(0, file.duration)
        val status = remote.status ?: legacyCategory(file.id, time)
        status.progressAt(BookPosition(file.id, time))
      }
    }
  if (progress.samePlace(content.progress)) return null
  return RemotePosition(this, progress, Instant.fromEpochMilliseconds(remote.playedAt))
}

private fun ReadingProgress.samePlace(other: ReadingProgress): Boolean =
  if (this is ReadingProgress.InProgress && other is ReadingProgress.InProgress)
    position.chapterId == other.position.chapterId &&
      abs(position.positionInChapter - other.position.positionInChapter) <= SAME_PLACE_MS
  else this == other

private const val SAME_PLACE_MS = 1500
