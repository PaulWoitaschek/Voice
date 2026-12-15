package voice.core.freebooks

import kotlin.time.Duration
import voice.core.data.freeBookCoverUrl

data class FreeBook(
  val identifier: String,
  val title: String,
  val author: String?,
  val rating: FreeBookRating? = null,
) {

  val coverUrl: String
    get() = freeBookCoverUrl(identifier)
}

data class FreeBookRating(
  val average: Double,
  val reviews: Int,
)

data class FreeBookPage(
  val books: List<FreeBook>,
  val hasMore: Boolean,
)

data class FreeBookDetail(
  val book: FreeBook,
  val chapters: List<FreeBookChapter>,
  val description: String? = null,
) {

  val duration: Duration = chapters.fold(Duration.ZERO) { sum, chapter -> sum + chapter.duration }
}

data class FreeBookChapter(
  val url: String,
  val name: String,
  val duration: Duration,
  val size: Long,
)
