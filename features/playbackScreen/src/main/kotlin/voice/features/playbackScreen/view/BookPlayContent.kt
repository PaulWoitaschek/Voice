@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.playbackScreen.view

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import kotlin.time.Duration
import voice.core.data.BookId
import voice.core.playback.history.PlaybackPosition
import voice.core.strings.R as StringsR
import voice.core.ui.MaxContentWidth
import voice.core.ui.R as UiR
import voice.core.ui.bookText
import voice.core.ui.entrance
import voice.core.ui.rememberEntranceState
import voice.features.playbackScreen.BookPlayViewState
import voice.features.playbackScreen.PlayerTimes

@Composable
internal fun BookPlayContent(
  contentPadding: PaddingValues,
  viewState: BookPlayViewState,
  bookId: BookId,
  clock: () -> Float,
  sideBySide: Boolean,
  onPlayClick: () -> Unit,
  onRewindClick: () -> Unit,
  onFastForwardClick: () -> Unit,
  onSeek: (start: PlaybackPosition, position: Duration) -> Unit,
  onSkipToNext: () -> Unit,
  onSkipToPrevious: () -> Unit,
  onCurrentChapterClick: () -> Unit,
  onSleepTimerClick: () -> Unit,
  onSpeedChangeClick: () -> Unit,
  onBookmarkClick: () -> Unit,
  onBookmarkLongClick: () -> Unit,
  onSkipSilenceClick: () -> Unit,
  onVolumeBoostClick: () -> Unit,
  onCloseClick: () -> Unit,
  onBookActionsClick: () -> Unit,
  onAuthorClick: (String) -> Unit,
  onJumpBack: (id: Long) -> Unit,
  onJumpBackExpire: (id: Long) -> Unit,
  onUpNextClick: (BookId) -> Unit,
  onMoreFromFeedClick: () -> Unit,
  onTimesChange: ((PlayerTimes) -> PlayerTimes) -> Unit,
) {
  val entrance = rememberEntranceState()
  var dragChapter by remember(bookId) { mutableStateOf<BookPlayViewState?>(null) }
  val chapter = dragChapter ?: viewState
  val cover: @Composable (Modifier) -> Unit = { modifier ->
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
      PlaybackCover(
        bookId = bookId,
        cover = viewState.cover,
        playing = viewState.playing,
        swipeEnabled = viewState.showPreviousNextButtons,
        onPlayPause = onPlayClick,
        onSwipeToNext = onSkipToNext,
        onSwipeToPrevious = onSkipToPrevious,
        modifier = Modifier.aspectRatio(1F),
      )
    }
  }
  val bookProgress: @Composable () -> Unit = {
    MediaControlsDirection {
      BookProgress(
        viewState = viewState,
        onTimesChange = onTimesChange,
        modifier = Modifier.fillMaxWidth().entrance(entrance, 1),
      )
    }
  }
  // product: with a single chapter, the seek bar already spans the whole book
  val showBookProgress = viewState.chapterCount > 1
  val percentFormat = remember { NumberFormat.getPercentInstance() }
  val title: @Composable () -> Unit = {
    TitleBlock(
      title = viewState.title,
      author = viewState.author,
      onAuthorClick = onAuthorClick,
      modifier = Modifier.fillMaxWidth().entrance(entrance, 0),
    )
  }
  val control: @Composable (Control) -> Unit = { control ->
    when (control) {
      // ux: side by side, these go under the cover, so phones in landscape fit the controls
      Control.Title -> if (!sideBySide) title()
      Control.BookProgress -> if (!sideBySide && showBookProgress) bookProgress()
      Control.Chapter ->
        if (viewState.showPreviousNextButtons) {
          MediaControlsDirection {
            ChapterSwitcher(
              chapterName = chapter.chapterName,
              chapterNumber = chapter.chapterNumber,
              chapterCount = chapter.chapterCount,
              onSkipToPrevious = onSkipToPrevious,
              onSkipToNext = onSkipToNext,
              onChapterClick = onCurrentChapterClick,
              modifier = Modifier.entrance(entrance, 2),
            )
          }
        }
      Control.Seek ->
        MediaControlsDirection {
          SeekSection(
            playedTime = chapter.playedTime,
            duration = chapter.duration,
            playing = viewState.playing,
            clock = clock,
            onDragStart = { dragChapter = viewState },
            onSeek = {
              onSeek(chapter.chapterStart, it)
              dragChapter = null
            },
            jumpBack = viewState.jumpBack,
            unavailable = viewState.unavailable,
            speed = if (showBookProgress) 1F else viewState.playbackSpeed,
            bookPercent =
              if (showBookProgress) null
              else percentFormat.format(viewState.bookProgress.toDouble()),
            onJumpBack = onJumpBack,
            onJumpBackExpire = onJumpBackExpire,
            showLength = viewState.times.seekBarLength,
            onShowLengthChange = {
              onTimesChange { times -> times.copy(seekBarLength = it) }
            },
            modifier = Modifier.fillMaxWidth().entrance(entrance, 3),
          )
        }
      Control.UpNext -> {
        val transition = updateTransition(viewState.endAction)
        transition.AnimatedVisibility(
          visible = { it != null },
          enter = fadeIn() + expandVertically(),
          exit = fadeOut() + shrinkVertically(),
        ) {
          // ux: while the card leaves, it keeps the book it showed
          val action = transition.targetState ?: transition.currentState
          val actionModifier = Modifier.fillMaxWidth().entrance(entrance, 3)
          when (action) {
            is BookPlayViewState.UpNextViewState ->
              UpNextCard(
                upNext = action,
                onClick = { onUpNextClick(action.id) },
                modifier = actionModifier,
              )
            is BookPlayViewState.MoreFromFeed ->
              FilledTonalButton(
                onClick = onMoreFromFeedClick,
                shapes = ButtonDefaults.shapes(),
                modifier = actionModifier,
              ) {
                Icon(
                  painterResource(UiR.drawable.ic_rss_feed),
                  contentDescription = null,
                  modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                  stringResource(StringsR.string.rss_more_from, action.title),
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            null -> Unit
          }
        }
      }
      // platform: ControlsLayout picks the height, and the play button fills it. Reading it with
      // BoxWithConstraints instead
      // would keep the shared play button from flying in when the player opens.
      Control.Transport ->
        MediaControlsDirection {
          TransportControls(
            bookId = bookId,
            playing = viewState.playing,
            skipAmount = viewState.skipAmount,
            onRewindClick = onRewindClick,
            onPlayClick = onPlayClick,
            onFastForwardClick = onFastForwardClick,
            modifier = Modifier.fillMaxWidth(),
          )
        }
      Control.Toolbar ->
        ActionToolbar(
          sleepTimerState = viewState.sleepTimerState,
          playbackSpeed = viewState.playbackSpeed,
          skipSilence = viewState.skipSilence,
          volumeBoostActive = viewState.volumeBoostActive,
          onSleepTimerClick = onSleepTimerClick,
          onSpeedClick = onSpeedChangeClick,
          onBookmarkClick = onBookmarkClick,
          onBookmarkLongClick = onBookmarkLongClick,
          onSkipSilenceClick = onSkipSilenceClick,
          onVolumeBoostClick = onVolumeBoostClick,
          // ux: with labels the toolbar may get wider than the padded column on narrow phones
          modifier = Modifier.wrapContentWidth(unbounded = true).entrance(entrance, 4),
        )
    }
  }

  if (sideBySide) {
    Row(
      modifier =
        Modifier.fillMaxSize().padding(contentPadding).padding(horizontal = HORIZONTAL_PADDING),
      horizontalArrangement = Arrangement.Center,
    ) {
      Column(
        modifier = Modifier.weight(1F).fillMaxHeight().padding(vertical = 8.dp),
      ) {
        Row(Modifier.fillMaxWidth()) {
          CloseButton(onClick = onCloseClick)
          Spacer(Modifier.weight(1F))
          // ux: the chapter switcher is the first to go when the window gets short
          if (viewState.showPreviousNextButtons) {
            ChaptersButton(onClick = onCurrentChapterClick)
          }
          BookActionsButton(onClick = onBookActionsClick)
        }
        cover(
          Modifier.weight(1F).fillMaxWidth().padding(vertical = 8.dp),
        )
        title()
        if (showBookProgress) {
          Spacer(Modifier.height(12.dp))
          bookProgress()
        }
      }
      Spacer(Modifier.width(32.dp))
      ControlsLayout(
        cover = null,
        control = control,
        modifier =
          Modifier.weight(1.3F, fill = false)
            .widthIn(max = MaxContentWidth)
            .fillMaxWidth()
            .fillMaxHeight(),
      )
    }
  } else {
    ControlsLayout(
      cover = {
        cover(
          Modifier.fillMaxSize().padding(vertical = 8.dp),
        )
      },
      control = control,
      modifier =
        Modifier.fillMaxSize()
          .padding(contentPadding)
          .wrapContentWidth()
          .widthIn(max = MaxContentWidth)
          .padding(horizontal = HORIZONTAL_PADDING),
    )
  }
}

/** order: The controls in the order they are stacked. */
private enum class Control(
  val gapAbove: Dp,
  val compactGapAbove: Dp,
) {
  Title(0.dp, 0.dp),
  BookProgress(12.dp, 12.dp),
  Chapter(16.dp, 12.dp),
  Seek(12.dp, 12.dp),
  UpNext(16.dp, 12.dp),
  Transport(8.dp, 8.dp),
  Toolbar(20.dp, 12.dp),
}

/** ux: When the height runs out, the controls give way from the end of this list. */
private val CONTROL_PRIORITY =
  listOf(
    Control.Transport,
    Control.Title,
    Control.UpNext,
    Control.Seek,
    Control.Toolbar,
    Control.Chapter,
    Control.BookProgress,
  )

/**
 * ux: Stacks the controls. When the height runs out, whole controls are left out in
 * [CONTROL_PRIORITY] order, so transport stays on screen and nothing that's shown is cut off or
 * scrolled away.
 *
 * With a [cover], the controls sit at the bottom and the cover takes the height above them. When
 * that's less than [MIN_COVER_HEIGHT], the controls turn compact first, and if that's not enough,
 * the cover gives way before any of the controls. Without a cover, the controls are centered, and
 * compact only when they don't fit otherwise.
 */
@Composable
private fun ControlsLayout(
  cover: (@Composable () -> Unit)?,
  control: @Composable (Control) -> Unit,
  modifier: Modifier = Modifier,
) {
  Layout(
    contents =
      listOf(cover ?: {}) + Control.entries.map { entry -> @Composable { control(entry) } },
    modifier = modifier,
  ) { slots, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val coverMeasurable = slots.first().firstOrNull()
    val measurables =
      Control.entries
        .zip(slots.drop(1))
        .mapNotNull { (control, measurables) -> measurables.firstOrNull()?.let { control to it } }
        .toMap()
    // order: transport is measured once its size is decided
    val placeables =
      measurables
        .filterKeys { it != Control.Transport }
        .mapValues { it.value.measure(Constraints.fixedWidth(width)) }

    fun playButtonSize(compact: Boolean): Int =
      (if (compact) COMPACT_PLAY_BUTTON else REGULAR_PLAY_BUTTON).roundToPx()
    fun verticalPadding(compact: Boolean): Int = (if (compact) 8.dp else 16.dp).roundToPx()
    fun gapAbove(
      control: Control,
      compact: Boolean,
    ): Int = (if (compact) control.compactGapAbove else control.gapAbove).roundToPx()
    // ux: the card's height animates, so the choices below take its full height, and only the stack
    // follows the animation
    val fullCardHeight = measurables[Control.UpNext]?.maxIntrinsicHeight(width)
    fun heightOf(
      controls: List<Control>,
      compact: Boolean,
      animated: Boolean = false,
    ): Int =
      2 * verticalPadding(compact) +
        controls.sumOf { control ->
          val controlHeight =
            (if (control == Control.UpNext && !animated) fullCardHeight else null)
              ?: placeables[control]?.height
              ?: playButtonSize(compact)
          controlHeight + if (control == controls.first()) 0 else gapAbove(control, compact)
        }

    val cardFits =
      heightOf(
        CONTROL_PRIORITY.take(CONTROL_PRIORITY.indexOf(Control.UpNext) + 1)
          .filter { it in measurables }
          .sorted(),
        compact = true,
      ) <= height
    // ux: the card is tall, and when it can't show, the other controls stay as they are without it
    val all = measurables.keys.filter { it != Control.UpNext || cardFits }.sorted()
    val minCover = MIN_COVER_HEIGHT.roundToPx()
    val compact =
      heightOf(all, compact = false) + (if (coverMeasurable != null) minCover else 0) > height
    val showCover = coverMeasurable != null && heightOf(all, compact) + minCover <= height
    var shown = all
    if (!showCover) {
      shown = emptyList()
      for (control in CONTROL_PRIORITY.filter { it in all }) {
        val more = (shown + control).sorted()
        // ux: transport stays, even when it doesn't fit
        if (shown.isNotEmpty() && heightOf(more, compact) > height) break
        shown = more
      }
    }
    val controlsHeight = heightOf(shown, compact, animated = true)
    val coverPlaceable =
      if (showCover) {
        coverMeasurable.measure(Constraints.fixed(width, height - controlsHeight))
      } else {
        null
      }
    val playButtonSize = playButtonSize(compact)
    val transportPlaceable =
      measurables.getValue(Control.Transport).measure(Constraints.fixed(width, playButtonSize))
    layout(width, height) {
      coverPlaceable?.place(0, 0)
      var y =
        verticalPadding(compact) +
          if (coverPlaceable != null) height - controlsHeight else (height - controlsHeight) / 2
      shown.forEach { control ->
        if (control != shown.first()) y += gapAbove(control, compact)
        val placeable = placeables[control] ?: transportPlaceable
        placeable.place(0, y)
        y += placeable.height
      }
    }
  }
}

private val HORIZONTAL_PADDING = 24.dp
private val REGULAR_PLAY_BUTTON = 104.dp
private val COMPACT_PLAY_BUTTON = 80.dp
private val MIN_COVER_HEIGHT = 120.dp

@Composable
private fun TitleBlock(
  title: String,
  author: String?,
  onAuthorClick: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier) {
    MarqueeText(
      text = title,
      style = MaterialTheme.typography.headlineSmallEmphasized.bookText(),
      bleed = HORIZONTAL_PADDING,
    )
    if (author != null) {
      MarqueeText(
        text = author,
        style = MaterialTheme.typography.titleMedium.bookText(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        bleed = HORIZONTAL_PADDING,
        modifier = Modifier.clickable(role = Role.Button) { onAuthorClick(author) },
      )
    }
  }
}

/**
 * ux: Media controls aren't mirrored in right to left layouts: like on a tape, playback runs from
 * left to right, so the timelines, chapter controls and transport controls stay in that order.
 */
@Composable
private fun MediaControlsDirection(content: @Composable () -> Unit) {
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}
