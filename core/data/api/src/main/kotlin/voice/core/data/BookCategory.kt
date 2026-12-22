package voice.core.data

import kotlinx.serialization.Serializable

@Serializable
public enum class BookCategory {
  CURRENT,
  NOT_STARTED,
  FINISHED,
}

public val Book.category: BookCategory
  get() = content.status

public fun Book.legacyCategory(chapterId: ChapterId, positionInChapter: Long): BookCategory {
  val position = chapters.takeWhile { it.id != chapterId }.sumOf { it.duration } + positionInChapter
  return id.legacyCategory(position, duration, chapterId == chapters.last().id)
}

// compat: Older databases and folder files stored only the position.
public fun BookId.legacyCategory(position: Long, duration: Long, lastFile: Boolean): BookCategory =
  when {
    position == 0L -> BookCategory.NOT_STARTED
    isAudioSeries && !lastFile -> BookCategory.CURRENT
    duration - position <= 5_000L -> BookCategory.FINISHED
    else -> BookCategory.CURRENT
  }
