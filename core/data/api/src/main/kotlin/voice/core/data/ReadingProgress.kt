package voice.core.data

public sealed interface ReadingProgress {
  public data object NotStarted : ReadingProgress

  public data class InProgress(val position: BookPosition) : ReadingProgress

  public data object Finished : ReadingProgress {
    public fun afterFileChange(previous: List<ChapterId>, files: List<ChapterId>): ReadingProgress {
      val appended = files.size > previous.size && files.subList(0, previous.size) == previous
      return afterAppend(if (appended) files[previous.size] else null)
    }

    public fun afterAppend(firstNew: ChapterId?): ReadingProgress =
      if (firstNew == null) this else InProgress(BookPosition(firstNew, 0))
  }
}

public val BookContent.progress: ReadingProgress
  get() = status.progressAt(BookPosition(currentChapter, positionInChapter))

public fun BookCategory.progressAt(position: BookPosition): ReadingProgress =
  when (this) {
    BookCategory.NOT_STARTED -> ReadingProgress.NotStarted
    BookCategory.CURRENT -> ReadingProgress.InProgress(position)
    BookCategory.FINISHED -> ReadingProgress.Finished
  }

public val ReadingProgress.status: BookCategory
  get() =
    when (this) {
      ReadingProgress.NotStarted -> BookCategory.NOT_STARTED
      is ReadingProgress.InProgress -> BookCategory.CURRENT
      ReadingProgress.Finished -> BookCategory.FINISHED
    }

public fun ReadingProgress.positionIn(chapters: List<Chapter>): BookPosition =
  when (this) {
    ReadingProgress.NotStarted -> BookPosition(chapters.first().id, 0)
    is ReadingProgress.InProgress -> position
    ReadingProgress.Finished -> BookPosition(chapters.last().id, chapters.last().duration)
  }

public fun BookContent.withProgress(
  progress: ReadingProgress,
  chapters: List<ChapterId> = this.chapters,
): BookContent {
  val stored =
    when (progress) {
      ReadingProgress.NotStarted -> BookPosition(chapters.first(), 0)
      is ReadingProgress.InProgress -> progress.position
      ReadingProgress.Finished -> BookPosition(chapters.last(), 0)
    }
  return copy(
    status = progress.status,
    chapters = chapters,
    currentChapter = stored.chapterId,
    positionInChapter = stored.positionInChapter,
  )
}
