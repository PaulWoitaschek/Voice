@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.playbackScreen.view

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DecimalFormat
import java.text.NumberFormat
import voice.core.strings.R
import voice.core.ui.BookBar
import voice.core.ui.formatTime
import voice.features.playbackScreen.BookPlayViewState
import voice.features.playbackScreen.PlayerTimes

@Composable
internal fun BookProgress(
  viewState: BookPlayViewState,
  onTimesChange: ((PlayerTimes) -> PlayerTimes) -> Unit,
  modifier: Modifier = Modifier,
) {
  val progress by
    animateFloatAsState(
      targetValue = viewState.bookProgress,
      animationSpec = spring(stiffness = Spring.StiffnessLow),
      label = "bookProgress",
    )
  val percentFormat = remember { NumberFormat.getPercentInstance() }
  val speedFormat = remember { DecimalFormat("0.0#") }
  val percent = percentFormat.format(viewState.bookProgress.toDouble())
  val times = viewState.times
  val atOneX = viewState.playbackSpeed in 0.99F..1.01F
  val atSpeed = !times.bookRealTimeLeft && !atOneX
  val remaining =
    (viewState.bookDuration - viewState.bookPlayedTime) /
      (if (atSpeed) viewState.playbackSpeed.coerceAtLeast(0.1F) else 1F).toDouble()
  val colors = MaterialTheme.colorScheme
  val segments = viewState.chapterSegments
  val currentSegment = viewState.chapterNumber - 1

  Column(
    modifier =
      modifier.semantics(mergeDescendants = true) {
        progressBarRangeInfo =
          ProgressBarRangeInfo(current = viewState.bookProgress, range = 0F..1F)
      },
  ) {
    BookBar(
      segments = segments,
      currentSegment = currentSegment,
      progress = progress,
    )
    Spacer(Modifier.height(6.dp))
    ProgressLine {
      Text(
        text =
          stringResource(
            R.string.playback_book_progress_read,
            if (times.bookTimeListened) formatTime(viewState.bookPlayedTime.inWholeMilliseconds)
            else percent,
          ),
        style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
        color = colors.primary,
        modifier =
          Modifier.clip(MaterialTheme.shapes.small).clickable {
            onTimesChange { it.copy(bookTimeListened = !it.bookTimeListened) }
          },
      )
      val remainingText = formatTime(remaining.inWholeMilliseconds)
      Text(
        text =
          if (!atSpeed) {
            stringResource(R.string.playback_book_progress_remaining, remainingText)
          } else {
            stringResource(
              R.string.playback_book_progress_remaining_at_speed,
              remainingText,
              speedFormat.format(viewState.playbackSpeed) + "×",
            )
          },
        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
        color = colors.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
          if (atOneX) Modifier
          else
            Modifier.clip(MaterialTheme.shapes.small).clickable {
              onTimesChange { it.copy(bookRealTimeLeft = !it.bookRealTimeLeft) }
            },
      )
    }
  }
}

// ux: with large text, the time left gets its own line rather than losing the speed to an ellipsis
@Composable
private fun ProgressLine(content: @Composable () -> Unit) {
  Layout(content = content) { measurables, constraints ->
    val (readMeasurable, leftMeasurable) = measurables
    val width = constraints.maxWidth
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val read = readMeasurable.measure(loose)
    val space = width - read.width - 8.dp.roundToPx()
    val oneLine = leftMeasurable.maxIntrinsicWidth(constraints.maxHeight) <= space
    val left = leftMeasurable.measure(loose)
    val height = if (oneLine) maxOf(read.height, left.height) else read.height + left.height
    layout(width, height) {
      if (oneLine) {
        read.place(0, (height - read.height) / 2)
        left.place(width - left.width, (height - left.height) / 2)
      } else {
        read.place(0, 0)
        left.place(width - left.width, read.height)
      }
    }
  }
}
