package voice.features.freeBooks

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import voice.core.freebooks.FreeBookGenre
import voice.core.freebooks.FreeBookLanguage

@Immutable
internal data class FreeBooksViewState(
  val language: FreeBookLanguage?,
  val content: FreeBooksContent,
  val sheet: FreeBookSheetViewState?,
  val genre: FreeBookGenre? = null,
  val tab: FreeBooksTab = FreeBooksTab.Series,
)

internal enum class FreeBooksTab {
  Series,
  Audiobooks,
}

@Immutable
internal sealed interface FreeBooksContent {

  data object Loading : FreeBooksContent

  data object Error : FreeBooksContent

  data class Empty(
    val search: String,
    val genre: FreeBookGenre? = null,
  ) : FreeBooksContent

  data class Books(
    val books: List<FreeBookViewState>,
    val more: More,
  ) : FreeBooksContent

  enum class More {
    None,
    Available,
    Loading,
    Failed,
  }
}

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
  val rating: Double? = null,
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
      val series: Boolean = false,
      val explicit: Boolean = false,
    ) : Detail
  }
}
