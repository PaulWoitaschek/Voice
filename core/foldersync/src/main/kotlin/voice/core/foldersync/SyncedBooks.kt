package voice.core.foldersync

import kotlin.time.Instant
import kotlin.uuid.Uuid
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.Bookmark
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.core.data.legacyCategory

internal fun List<Book>.toSyncedBook(
  bookmarks: Map<ChapterId, List<Bookmark>>,
  own: SyncedBook?,
  ownFileExists: Boolean,
  now: Long,
): SyncedBook {
  val played = played()
  val files = played.content.metadata
  // guard: the bookmarks of every copy, so playing another copy doesn't look like deleting them
  val localBookmarks = flatMap { copy ->
    copy.chapters.flatMapIndexed { file, chapter ->
      bookmarks[chapter.id].orEmpty().map { it.id.value to it.synced(file, own, now) }
    }
  }
    .toMap()
  val deletedNow = (own?.bookmarks.orEmpty().keys - localBookmarks.keys).associateWith { now }
  return SyncedBook(
    place = played.place(own?.place),
    name = syncedText(played.custom.name, files.name, own?.name, ownFileExists, now),
    author = syncedText(played.custom.author, files.author, own?.author, ownFileExists, now),
    series = syncedText(played.custom.series, files.series, own?.series, ownFileExists, now),
    part = syncedText(played.custom.part, files.part, own?.part, ownFileExists, now),
    hidden = syncedHidden(played.custom.hidden, own?.hidden, ownFileExists, now),
    bookmarks = localBookmarks,
    deletedBookmarks = own?.deletedBookmarks.orEmpty() - localBookmarks.keys + deletedNow,
  )
}

// guard: not an edit, but a device whose folders have other names would take it as one
internal fun SyncedBook.withoutFilesNames(copies: List<Book>): SyncedBook {
  val files = copies.played().content.metadata
  return copy(
    name = name?.takeUnless { it.isFrom(files.name) },
    author = author?.takeUnless { it.isFrom(files.author) },
    series = series?.takeUnless { it.isFrom(files.series) },
    part = part?.takeUnless { it.isFrom(files.part) },
  )
}

// guard: a null value goes back to the files, which still has to reach the other devices
private fun SyncedText.isFrom(files: String?): Boolean = value != null && value == files

// guard: An imported position can tie the copies. An unedited copy must not clear a custom title.
private fun List<Book>.played(): Book =
  maxWith(
    compareBy<Book> { it.content.lastPlayedAt }
      .thenBy {
        with(it.custom) {
          name != null || author != null || series != null || part != null || hidden
        }
      },
  )

private fun Book.place(previous: SyncedPlace?): SyncedPlace? {
  val place = content.place() ?: return null
  if (previous == null || previous.status != null) return place
  // compat: Leave an unchanged entry from an older app alone.
  val legacy = legacyCategory(content.currentChapter, content.positionInChapter)
  return if (previous.copy(status = legacy) == place) previous else place
}

internal fun BookContent.place(): SyncedPlace? {
  if (lastPlayedAt == Instant.fromEpochMilliseconds(0)) return null
  return SyncedPlace(
    file = currentChapterIndex,
    position = positionInChapter,
    playedAt = lastPlayedAt.toEpochMilliseconds(),
    status = status,
  )
}

private fun syncedText(
  custom: String?,
  files: String?,
  own: SyncedText?,
  ownFileExists: Boolean,
  now: Long,
): SyncedText? =
  when {
    // guard: the files' name can come from a folder name that differs between devices, and a name
    // equal to it isn't kept
    own != null -> if ((own.value ?: files) == (custom ?: files)) own else SyncedText(custom, now)
    custom == null -> null
    // product: a name given before this device synced the folder loses against one changed since
    else -> SyncedText(custom, changedAt = if (ownFileExists) now else 0)
  }

private fun syncedHidden(
  hidden: Boolean,
  own: SyncedFlag?,
  ownFileExists: Boolean,
  now: Long,
): SyncedFlag? =
  when {
    own != null -> if (own.value == hidden) own else SyncedFlag(hidden, now)
    !hidden -> null
    // product: like a name, hiding before this device synced the folder loses against a change
    // since
    else -> SyncedFlag(true, changedAt = if (ownFileExists) now else 0)
  }

private fun Bookmark.synced(
  file: Int,
  own: SyncedBook?,
  now: Long,
): SyncedBookmark {
  val known = own?.bookmarks?.get(id.value)
  val synced =
    SyncedBookmark(
      file = file,
      time = time,
      title = title,
      kind = kind,
      addedAt = addedAt.toEpochMilliseconds(),
      changedAt = known?.changedAt ?: addedAt.toEpochMilliseconds(),
    )
  // guard: undoing a delete brings back a bookmark this device wrote as deleted
  val changed =
    if (known != null) synced != known else own?.deletedBookmarks?.containsKey(id.value) == true
  return if (changed) synced.copy(changedAt = now) else synced
}

internal fun SyncedBook.forBook(
  book: Book,
  mine: SyncedBook,
  byId: Map<Uuid, Bookmark>,
  deletions: Map<Uuid, Long>,
): SyncedBook {
  // guard: A bookmark we cannot import would look deleted when we read back the book.
  val valid = buildMap {
    for ((id, note) in bookmarks) {
      if (id !in mine.bookmarks) {
        if (id in byId) continue
        val deleted = deletions[id]
        if (deleted != null && (note.changedAt <= deleted || id !in mine.deletedBookmarks)) continue
      }
      val chapter = book.chapters.getOrNull(note.file) ?: continue
      put(id, note.copy(time = note.time.coerceIn(0, chapter.duration)))
    }
  }
  return copy(bookmarks = valid)
}

internal fun SyncedBook.with(other: SyncedBook): SyncedBook {
  val newerBookmarks =
    (other.bookmarks.keys + other.deletedBookmarks.keys)
      .filter { other.bookmarkChangedAt(it) > bookmarkChangedAt(it) }
      .toSet()
  return SyncedBook(
    place = newer(place, other.place) { it.playedAt },
    name = newer(name, other.name) { it.changedAt },
    author = newer(author, other.author) { it.changedAt },
    series = newer(series, other.series) { it.changedAt },
    part = newer(part, other.part) { it.changedAt },
    hidden = newer(hidden, other.hidden) { it.changedAt },
    bookmarks = bookmarks - newerBookmarks + other.bookmarks.filterKeys { it in newerBookmarks },
    deletedBookmarks =
      deletedBookmarks - newerBookmarks +
        other.deletedBookmarks.filterKeys { it in newerBookmarks },
  )
}

private fun SyncedBook.bookmarkChangedAt(id: Uuid): Long {
  return bookmarks[id]?.changedAt ?: deletedBookmarks[id] ?: Long.MIN_VALUE
}

internal fun SyncedBook.metadataChanged(mine: SyncedBook): Boolean =
  name != mine.name ||
    author != mine.author ||
    series != mine.series ||
    part != mine.part ||
    hidden != mine.hidden

internal fun CustomMetadata.merge(
  original: CustomMetadata,
  mine: SyncedBook,
  newest: SyncedBook,
): CustomMetadata {
  fun String?.merge(before: String?, local: SyncedText?, incoming: SyncedText?): String? =
    if (this == before && (before == null || before == local?.value) && incoming != local) {
      incoming?.value
    } else this

  return copy(
    name = name.merge(original.name, mine.name, newest.name),
    author = author.merge(original.author, mine.author, newest.author),
    series = series.merge(original.series, mine.series, newest.series),
    part = part.merge(original.part, mine.part, newest.part),
    hidden =
      if (hidden == original.hidden && newest.hidden != mine.hidden && newest.hidden != null) {
        newest.hidden.value
      } else {
        hidden
      },
  )
}

private inline fun <T : Any> newer(
  mine: T?,
  other: T?,
  time: (T) -> Long,
): T? =
  when {
    other == null -> mine
    mine == null || time(other) > time(mine) -> other
    else -> mine
  }
