package voice.core.data.repo

import androidx.room.withTransaction
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.CustomMetadata
import voice.core.data.ReadingProgress
import voice.core.data.SQLITE_MAX_VARIABLE_NUMBER
import voice.core.data.progress
import voice.core.data.repo.internals.AppDb
import voice.core.data.runForMaxSqlVariableNumber
import voice.core.data.withProgress

@ContributesBinding(AppScope::class)
public class ScannedBookRepoImpl(
  private val db: AppDb,
  private val contentRepo: BookContentRepoImpl,
  private val customRepo: CustomMetadataRepoImpl,
  private val chapterRepo: ChapterRepoImpl,
) : ScannedBookRepo {

  override suspend fun save(
    previous: BookContent?,
    scanned: BookContent,
    move: BookMove?,
    replacements: List<Chapter>,
  ): Set<BookId>? = contentRepo.withBooksLocked { books ->
    val current = books.find { it.id == scanned.id }
    if (current?.chapters != previous?.chapters) return@withBooksLocked null
    val sources = books.filter { it.id in move?.books.orEmpty() }
    if (
      move != null &&
        (sources.size != move.books.size || sources.any { it.chapters != move.books[it.id] })
    ) {
      return@withBooksLocked null
    }

    val files = current?.withFiles(scanned.chapters, scanned.metadata) ?: scanned
    val same = sources.find { it.id == move?.sameBook }
    val playedHere = sources.filter { it.currentChapter in move?.chapters.orEmpty() }
    val moved = if (move == null) files else move.applyTo(files, same, playedHere)
    val replacement = replacements.find { it.id == moved.currentChapter }
    val updated =
      if (
        replacement != null &&
          moved.positionInChapter > replacement.duration &&
          replacement.duration < (chapterRepo.get(replacement.id)?.duration ?: 0L)
      )
        moved.copy(positionInChapter = replacement.duration)
      else moved
    val changed =
      sources.filter { it.isActive }.map { it.copy(isActive = false) } +
        listOfNotNull(updated.takeIf { it != current || replacements.isNotEmpty() })
    val movedIds = playedHere.map { it.id }
    customRepo.withCustomsLocked { customs ->
      val custom = customs[updated.id] ?: CustomMetadata(updated.id)
      val edits =
        if (same == null) custom
        else customs[same.id]?.copy(bookId = updated.id) ?: CustomMetadata(updated.id)
      val renamed = edits.followingFiles(updated.metadata).takeIf { it != custom }
      // order: cancellation after the commit must not leave the caches behind
      withContext(NonCancellable) {
        db.withTransaction {
          if (replacements.isNotEmpty()) db.chapterDao().insertAll(replacements)
          if (changed.isNotEmpty()) db.bookContentDao().insertAll(changed)
          if (move != null) {
            moveBookmarks(move, updated.id)
            move.books.keys.chunked(SQLITE_MAX_VARIABLE_NUMBER).forEach {
              db.listeningEventDao().moveHistory(it, updated.id, move.chapters)
            }
            // product: sessions do not store a file, so they follow the last position
            movedIds.chunked(SQLITE_MAX_VARIABLE_NUMBER).forEach { db.moveStats(it, updated.id) }
          }
          if (renamed != null) customRepo.write(renamed)
        }
        if (replacements.isNotEmpty()) chapterRepo.publish(replacements)
        if (renamed != null) customRepo.publish(renamed)
        if (changed.isNotEmpty()) contentRepo.publish(books, changed)
      }
    }
    movedIds.toSet()
  }

  private suspend fun moveBookmarks(move: BookMove, to: BookId) {
    val dao = db.bookmarkDao()
    move.chapters.keys
      .toList()
      .runForMaxSqlVariableNumber { dao.allForChapters(it) }
      .filter { it.bookId in move.books }
      .forEach { bookmark ->
        dao.addBookmark(
          bookmark.copy(bookId = to, chapterId = move.chapters.getValue(bookmark.chapterId)),
        )
      }
  }
}

private fun BookMove.applyTo(
  content: BookContent,
  same: BookContent?,
  playedHere: List<BookContent>,
): BookContent {
  val withEdits =
    if (same == null) content
    else
      content.copy(
        addedAt = same.addedAt,
        metadata = content.metadata.copy(cover = content.metadata.cover ?: same.metadata.cover),
      )
  val source =
    playedHere.maxWithOrNull(
      compareBy<BookContent> { it.lastPlayedAt }.thenBy { it.id == sameBook },
    ) ?: return withEdits
  if (
    source.lastPlayedAt < content.lastPlayedAt ||
      (source.lastPlayedAt == content.lastPlayedAt && source != same)
  )
    return withEdits
  val progress =
    when (val saved = source.progress) {
      is ReadingProgress.InProgress ->
        ReadingProgress.InProgress(
          BookPosition(
            chapters.getValue(saved.position.chapterId),
            saved.position.positionInChapter,
          ),
        )
      ReadingProgress.Finished -> {
        val last = chapters.getValue(source.currentChapter)
        val next = content.chapters.getOrNull(content.chapters.indexOf(last) + 1)
        ReadingProgress.Finished.afterAppend(next)
      }
      ReadingProgress.NotStarted -> saved
    }
  return withEdits
    .withProgress(progress)
    .copy(
      lastPlayedAt = source.lastPlayedAt,
      playbackSpeed = source.playbackSpeed,
      skipSilence = source.skipSilence,
      gain = source.gain,
      markedCompletedAt = source.markedCompletedAt,
      startedBeforeMark = source.startedBeforeMark,
    )
}
