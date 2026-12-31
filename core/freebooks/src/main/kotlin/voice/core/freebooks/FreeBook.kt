package voice.core.freebooks

import kotlin.time.Duration
import kotlinx.serialization.Serializable
import voice.core.data.BookId
import voice.core.data.audioSeriesId

data class FreeBook(
  val identifier: String,
  val title: String,
  val author: String?,
  val feedUrl: String,
  val coverUrl: String,
  val pick: SeriesPick? = null,
) {
  val id: BookId
    get() = audioSeriesId(identifier)
}

enum class SeriesSection {
  Tonight,
  Nonfiction,
  LongListens,
}

data class SeriesPick(
  val section: SeriesSection,
  val position: Int,
  val duration: Duration,
  val episodes: Int,
  val genre: String,
  val pitch: String,
)

data class FreeBookDetail(
  val book: FreeBook,
  val chapters: List<FreeBookChapter>,
  val description: String? = null,
  val explicit: Boolean = false,
) {

  val duration: Duration = chapters.fold(Duration.ZERO) { sum, chapter -> sum + chapter.duration }
}

@Serializable
data class FreeBookChapter(
  val url: String,
  val name: String,
  val duration: Duration,
  val size: Long,
  val guid: String? = null,
  val season: Int? = null,
  val number: Int? = null,
  val published: String? = null,
  val bonus: Boolean = false,
)
