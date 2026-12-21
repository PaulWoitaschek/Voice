package voice.features.playbackScreen

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.playback.PlaybackFailure
import voice.core.playback.misc.Decibel

@Immutable
data class BookPlayViewState(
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
  val chapterChoices: List<ChapterChoice> = emptyList(),
  val unavailable: Boolean = false,
  val playbackFailure: PlaybackFailure? = null,
  val upNext: UpNextViewState? = null,
  val times: PlayerTimes = PlayerTimes(),
) {

  @Immutable
  data class ChapterChoice(
    val number: Int,
    val name: String?,
    val time: String,
    val chapterId: ChapterId,
    val startMs: Long,
  )

  @Immutable
  data class UpNextViewState(
    val id: BookId,
    val title: String,
    val series: String?,
    val cover: String?,
    val unavailable: Boolean,
  )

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
      data object WithEndOfChapter : Enabled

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

  data object SelectChapterDialog : BookPlayDialogViewState

  @JvmInline value class SleepTimer(val viewState: SleepTimerViewState) : BookPlayDialogViewState
}
