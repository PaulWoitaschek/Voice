package voice.features.playbackScreen

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import voice.core.data.BookId
import voice.core.playback.PlaybackFailure
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.misc.Decibel

@Immutable
data class BookPlayViewState(
  val chapterStart: PlaybackPosition,
  val chapterName: String?,
  val showPreviousNextButtons: Boolean,
  val title: String,
  val author: String?,
  val sleepTimerState: SleepTimerViewState,
  val playedTime: Duration,
  val duration: Duration,
  val playing: Boolean,
  val cover: String?,
  val skipSilence: Boolean,
  val playbackSpeed: Float,
  val volumeBoostActive: Boolean,
  val chapterNumber: Int,
  val chapterCount: Int,
  val bookPlayedTime: Duration,
  val bookDuration: Duration,
  val chapterSegments: List<Float>,
  val skipAmount: Duration,
  val jumpBack: JumpBackViewState?,
  val unavailable: Boolean = false,
  val playbackFailure: PlaybackFailure? = null,
  val endAction: EndAction? = null,
  val times: PlayerTimes = PlayerTimes(),
) {

  @Immutable sealed interface EndAction

  @Immutable data class MoreFromFeed(val title: String) : EndAction

  @Immutable
  data class UpNextViewState(
    val id: BookId,
    val title: String,
    val series: String?,
    val cover: String?,
    val unavailable: Boolean,
  ) : EndAction

  @Immutable
  data class JumpBackViewState(
    val id: Long,
    val time: String,
    val chapterNumber: Int?,
    val elapsed: Duration,
  )

  val bookProgress: Float
    get() =
      if (bookDuration > Duration.ZERO) {
        (bookPlayedTime / bookDuration).toFloat().coerceIn(0F, 1F)
      } else {
        0F
      }

  sealed interface SleepTimerViewState {
    data object Disabled : SleepTimerViewState

    sealed interface Enabled : SleepTimerViewState {
      data class WithEndOfChapter(val leftDuration: Duration?) : Enabled

      @JvmInline value class WithDuration(val leftDuration: Duration) : Enabled
    }
  }

  init {
    require(duration > Duration.ZERO) {
      "Duration must be positive, was $duration"
    }
  }
}

internal sealed interface BookPlayDialogViewState {
  data class SpeedDialog(val speed: Float) : BookPlayDialogViewState

  data class VolumeGainDialog(
    val gain: Decibel,
    val valueFormatted: String,
    val maxGain: Decibel,
  ) : BookPlayDialogViewState

  data class SelectChapterDialog(val items: List<ItemViewState>) : BookPlayDialogViewState {

    data class ItemViewState(
      val start: PlaybackPosition,
      val number: Int,
      val name: String?,
      val time: String,
    )
  }

  data class SleepChapterDialog(val items: List<SelectChapterDialog.ItemViewState>) :
    BookPlayDialogViewState

  @JvmInline value class SleepTimer(val viewState: SleepTimerViewState) : BookPlayDialogViewState
}
