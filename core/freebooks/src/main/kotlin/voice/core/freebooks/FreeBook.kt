package voice.core.freebooks

import kotlin.time.Duration
import voice.core.data.BookId
import voice.core.data.audioSeriesId
import voice.core.data.freeBookCoverUrl
import voice.core.data.freeBookId
import voice.core.data.isAudioSeries

data class FreeBook(
  val identifier: String,
  val title: String,
  val author: String?,
  val rating: FreeBookRating? = null,
  val series: AudioSeriesSource? = null,
) {

  val id: BookId
    get() = if (series == null) freeBookId(identifier) else audioSeriesId(identifier)

  val coverUrl: String
    get() = series?.coverUrl ?: freeBookCoverUrl(identifier)
}

data class AudioSeriesSource(
  val feedUrl: String,
  val coverUrl: String,
)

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
  val explicit: Boolean = false,
) {

  val duration: Duration = chapters.fold(Duration.ZERO) { sum, chapter -> sum + chapter.duration }
}

data class FreeBookChapter(
  val url: String,
  val name: String,
  val duration: Duration,
  val size: Long,
  val guid: String? = null,
)

val BookId.analyticsKind: String
  get() = if (isAudioSeries) "series" else "audiobook"
