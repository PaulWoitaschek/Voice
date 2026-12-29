package voice.core.data

import java.io.File

public data class Book(
  val content: BookContent,
  val chapters: List<Chapter>,
  val custom: CustomMetadata,
) {

  val id: BookId = content.id

  init {
    check(chapters.size == content.chapters.size) {
      "The book has ${chapters.size} chapters, but the content lists ${content.chapters.size}"
    }
    check(chapters.map { it.id } == content.chapters) {
      "The chapters are in a different order than in the content"
    }
    check(custom.bookId == id) {
      "The custom metadata belongs to another book"
    }
  }

  val name: String
    get() = custom.name ?: content.metadata.name

  val author: String?
    get() = custom.author ?: content.metadata.author

  val cover: File?
    get() = custom.cover ?: content.metadata.cover

  val series: String?
    get() = custom.series ?: content.metadata.series

  val part: String?
    get() = custom.part ?: content.metadata.part

  val coverUrl: String?
    get() = cover?.toURI()?.toString() ?: serverCoverUrl

  // guard: each change of the book on the server can bring a new cover, so it gets a new url
  val serverCoverUrl: String?
    get() =
      if (id.isRemote) {
        "${id.value}/cover?ts=${chapters.first().fileLastModified.toEpochMilliseconds()}&format=webp"
      } else {
        // mirror: [voice.core.freebooks.AudioSeriesCovers] turns the id of a series into its cover
        id.value.takeIf { id.isAudioSeries }
      }

  val currentChapterIndex: Int =
    when (content.status) {
      BookCategory.NOT_STARTED -> 0
      BookCategory.CURRENT -> content.currentChapterIndex
      BookCategory.FINISHED -> chapters.lastIndex
    }
  val currentChapter: Chapter = chapters[currentChapterIndex]
  val positionInChapter: Long = content.progress.positionIn(chapters).positionInChapter
  val currentMark: ChapterMark = currentChapter.markForPosition(positionInChapter)

  val duration: Long = chapters.sumOf { it.duration }
  val position: Long =
    chapters.subList(0, currentChapterIndex).sumOf { it.duration } + positionInChapter

  public inline fun update(update: (BookContent) -> BookContent): Book {
    return copy(content = update(content))
  }

  public fun withElapsedPosition(
    elapsedTime: Long,
    playbackSpeed: Float,
  ): Book {
    val addedAudioTime = (elapsedTime * playbackSpeed).toLong()
    var remainingPositionInChapter = positionInChapter + addedAudioTime
    for (index in currentChapterIndex until chapters.size) {
      val chapter = chapters[index]
      if (remainingPositionInChapter < chapter.duration || index == chapters.lastIndex) {
        return update {
          it.copy(
            status = BookCategory.CURRENT,
            currentChapter = chapter.id,
            positionInChapter = remainingPositionInChapter.coerceAtMost(chapter.duration),
          )
        }
      }
      remainingPositionInChapter -= chapter.duration
    }

    return this
  }
}
