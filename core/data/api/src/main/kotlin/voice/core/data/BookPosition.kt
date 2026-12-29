package voice.core.data

public data class BookPosition(
  val chapterId: ChapterId,
  val positionInChapter: Long,
)

// guard: A temporary shorter edition must preserve entry times until the original files return.
public fun List<Chapter>.entryAt(positionMs: Long, preferEndOf: ChapterId? = null): BookPosition {
  var remaining = positionMs
  forEachIndexed { index, chapter ->
    val atOriginalEnd = remaining == chapter.duration && chapter.id == preferEndOf
    if (remaining < chapter.duration || atOriginalEnd || index == lastIndex) {
      return BookPosition(chapter.id, remaining)
    }
    remaining -= chapter.duration
  }
  error("A book always has chapters")
}

public fun List<Chapter>.positionInBook(
  chapterId: ChapterId,
  positionInChapter: Long,
): Long? {
  if (none { it.id == chapterId }) return null
  return takeWhile { it.id != chapterId }.sumOf { it.duration } + positionInChapter
}
