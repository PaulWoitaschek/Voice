package voice.core.data

public sealed interface ReadingProgress {
  public data object NotStarted : ReadingProgress

  public data class InProgress(val position: BookPosition) : ReadingProgress

  public data class Finished(val position: BookPosition) : ReadingProgress
}

public val BookContent.progress: ReadingProgress
  get() = status.progressAt(BookPosition(currentChapter, positionInChapter))

public fun BookCategory.progressAt(position: BookPosition): ReadingProgress =
  when (this) {
    BookCategory.NOT_STARTED -> ReadingProgress.NotStarted
    BookCategory.CURRENT -> ReadingProgress.InProgress(position)
    BookCategory.FINISHED -> ReadingProgress.Finished(position)
  }

public fun BookContent.withProgress(progress: ReadingProgress): BookContent =
  when (progress) {
    ReadingProgress.NotStarted ->
      copy(
        status = BookCategory.NOT_STARTED,
        currentChapter = chapters.first(),
        positionInChapter = 0,
      )
    is ReadingProgress.InProgress -> at(BookCategory.CURRENT, progress.position)
    is ReadingProgress.Finished -> at(BookCategory.FINISHED, progress.position)
  }

// guard: The statistics can retain a manual finish from a previous listen.
public fun BookContent.statusAfterRefresh(hasNewFiles: Boolean): BookCategory =
  if (hasNewFiles && status == BookCategory.FINISHED && markedCompletedAt != lastPlayedAt)
    BookCategory.CURRENT
  else status

private fun BookContent.at(status: BookCategory, position: BookPosition): BookContent =
  copy(
    status = status,
    currentChapter = position.chapterId,
    positionInChapter = position.positionInChapter,
  )
