package voice.features.freeBooks

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import voice.core.freebooks.FreeBookLanguage
import voice.core.freebooks.RssSource
import voice.core.freebooks.SeriesPick
import voice.core.freebooks.SeriesSection

@Immutable
internal data class FreeBooksViewState(
  val language: FreeBookLanguage?,
  val content: FreeBooksContent?,
  val sheet: FreeBookSheetViewState?,
  val sources: List<RssSource>?,
)

@Immutable
internal sealed interface FreeBooksContent {

  data object Loading : FreeBooksContent

  data object Error : FreeBooksContent

  data class Empty(val search: String) : FreeBooksContent

  data class Books(
    val books: List<FreeBookViewState>,
    val picks: Map<SeriesSection, List<Recommendation>> = emptyMap(),
  ) : FreeBooksContent
}

@Immutable internal data class Recommendation(val book: FreeBookViewState, val pick: SeriesPick)

@Immutable
internal data class FreeBookViewState(
  val identifier: String,
  val title: String,
  val author: String?,
  val cover: String,
  val inLibrary: Boolean,
)

@Immutable
internal data class FreeBookSheetViewState(
  val book: FreeBookViewState,
  val detail: Detail,
) {

  @Immutable
  sealed interface Detail {

    data object Loading : Detail

    data object Error : Detail

    data class Loaded(
      val chapterCount: Int,
      val duration: Duration,
      val description: String? = null,
      val sample: SampleState = SampleState.Stopped,
      val explicit: Boolean = false,
    ) : Detail
  }
}
