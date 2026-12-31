@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.playbackScreen

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue.Expanded
import androidx.compose.material3.SheetValue.Hidden
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR

private val PRESETS = listOf(5, 15, 30, 60).map { it.minutes }

@Composable
internal fun SleepTimerDialog(
  viewState: SleepTimerViewState,
  onDismiss: () -> Unit,
  onIncrementSleepTime: () -> Unit,
  onDecrementSleepTime: () -> Unit,
  onAcceptSleepTime: (Duration) -> Unit,
  onAcceptSleepAtEndOfChapter: () -> Unit,
  onPickSleepChapter: () -> Unit,
  modifier: Modifier = Modifier,
) {
  ModalBottomSheet(
    modifier = modifier,
    onDismissRequest = onDismiss,
    sheetState =
      rememberBottomSheetState(
        initialValue = Hidden,
        enabledValues = setOf(Hidden, Expanded),
      ),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text(
        modifier = Modifier.fillMaxWidth(),
        text = stringResource(id = StringsR.string.sleep_timer_dialog_title),
        style = MaterialTheme.typography.headlineSmallEmphasized,
        textAlign = TextAlign.Center,
      )
      Spacer(modifier = Modifier.height(24.dp))
      val presetShapes =
        listOf(
          MaterialShapes.Cookie6Sided,
          MaterialShapes.Sunny,
          MaterialShapes.Cookie9Sided,
          MaterialShapes.SoftBurst,
        )
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
      ) {
        PRESETS.forEachIndexed { index, time ->
          PresetButton(
            time = time,
            polygon = presetShapes[index],
            containerColor =
              if (index % 2 == 0) {
                MaterialTheme.colorScheme.primaryContainer
              } else {
                MaterialTheme.colorScheme.tertiaryContainer
              },
            contentColor =
              if (index % 2 == 0) {
                MaterialTheme.colorScheme.onPrimaryContainer
              } else {
                MaterialTheme.colorScheme.onTertiaryContainer
              },
            onClick = { onAcceptSleepTime(time) },
            // ux: shrinks evenly when four don't fit, e.g. with a large display size
            modifier = Modifier.weight(1F, fill = false),
          )
        }
      }
      Spacer(modifier = Modifier.height(24.dp))
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
      ) {
        Row(
          modifier = Modifier.padding(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          ContinuousPressIcon(
            onEmit = onDecrementSleepTime,
            icon = UiR.drawable.ic_remove,
            contentDescription =
              stringResource(id = StringsR.string.sleep_timer_dialog_action_decrement),
          )
          AnimatedContent(
            modifier = Modifier.weight(1F),
            targetState = viewState.customSleepTime,
            transitionSpec = {
              val up = targetState > initialState
              val enter = slideInVertically { height -> if (up) height else -height } + fadeIn()
              val exit = slideOutVertically { height -> if (up) -height else height } + fadeOut()
              (enter togetherWith exit).using(SizeTransform(clip = false))
            },
            contentAlignment = Alignment.Center,
            label = "customSleepTime",
          ) { time ->
            Text(
              modifier = Modifier.fillMaxWidth(),
              text = minutes(time),
              style = MaterialTheme.typography.titleLargeEmphasized,
              textAlign = TextAlign.Center,
            )
          }
          ContinuousPressIcon(
            onEmit = onIncrementSleepTime,
            icon = UiR.drawable.ic_add,
            contentDescription =
              stringResource(id = StringsR.string.sleep_timer_dialog_action_increment),
          )
          FilledIconButton(
            onClick = { onAcceptSleepTime(viewState.customSleepTime) },
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(IconButtonDefaults.mediumContainerSize()),
          ) {
            Icon(
              painter = painterResource(UiR.drawable.ic_check),
              contentDescription = minutes(viewState.customSleepTime),
            )
          }
        }
      }
      Spacer(modifier = Modifier.height(12.dp))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilledTonalButton(
          modifier = Modifier.weight(1F).height(56.dp),
          onClick = onAcceptSleepAtEndOfChapter,
          shapes = ButtonDefaults.shapes(),
        ) {
          Icon(painter = painterResource(UiR.drawable.ic_bedtime), contentDescription = null)
          Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
          Text(
            modifier = Modifier.weight(1F),
            text = stringResource(id = StringsR.string.sleep_timer_end_of_chapter),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        FilledTonalButton(
          modifier = Modifier.weight(1F).height(56.dp),
          onClick = onPickSleepChapter,
          shapes = ButtonDefaults.shapes(),
        ) {
          Icon(painter = painterResource(UiR.drawable.ic_view_list), contentDescription = null)
          Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
          Text(
            modifier = Modifier.weight(1F),
            text = stringResource(id = StringsR.string.sleep_timer_pick_chapter),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Spacer(modifier = Modifier.height(16.dp))
      Text(
        modifier = Modifier.fillMaxWidth(),
        text = stringResource(id = StringsR.string.sleep_timer_dialog_shake_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
    }
  }
}

@Composable
private fun PresetButton(
  time: Duration,
  polygon: RoundedPolygon,
  containerColor: Color,
  contentColor: Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val interactionSource = remember { MutableInteractionSource() }
  val pressed by interactionSource.collectIsPressedAsState()
  val rotation by
    animateFloatAsState(
      targetValue = if (pressed) 60F else 0F,
      animationSpec = spring(dampingRatio = 0.4F, stiffness = Spring.StiffnessMediumLow),
      label = "presetRotation",
    )
  val scale by
    animateFloatAsState(
      targetValue = if (pressed) 0.88F else 1F,
      animationSpec = spring(dampingRatio = 0.4F, stiffness = Spring.StiffnessMedium),
      label = "presetScale",
    )
  val shape = polygon.toShape()
  val description = minutes(time)
  Box(
    modifier =
      modifier
        .widthIn(max = 76.dp)
        .aspectRatio(1F)
        .graphicsLayer {
          scaleX = scale
          scaleY = scale
        }
        .clickable(
          interactionSource = interactionSource,
          indication = null,
          role = Role.Button,
          onClick = onClick,
        )
        .semantics { contentDescription = description },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier =
        Modifier.fillMaxSize()
          .graphicsLayer { rotationZ = rotation }
          .background(containerColor, shape),
    )
    Column(
      modifier = Modifier.clearAndSetSemantics {},
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text(
        text = time.inWholeMinutes.toString(),
        style = MaterialTheme.typography.titleLargeEmphasized,
        color = contentColor,
      )
      Text(
        text = stringResource(StringsR.string.sleep_timer_dialog_minutes_short),
        style = MaterialTheme.typography.labelSmall,
        color = contentColor,
      )
    }
  }
}

@Composable
private fun ContinuousPressIcon(
  onEmit: () -> Unit,
  @DrawableRes icon: Int,
  contentDescription: String,
  modifier: Modifier = Modifier,
) {
  var isPressed by remember { mutableStateOf(false) }

  LaunchedEffect(isPressed, onEmit) {
    if (isPressed) {
      delay(500.milliseconds)
      while (isPressed) {
        onEmit()
        delay(100.milliseconds)
      }
    }
  }
  val interactionSource = remember { MutableInteractionSource() }
  Icon(
    painter = painterResource(icon),
    contentDescription = contentDescription,
    modifier =
      modifier
        .size(48.dp)
        .combinedClickable(
          interactionSource = interactionSource,
          indication = ripple(bounded = false),
          onClick = onEmit,
          onLongClick = { isPressed = true },
        )
        .padding(12.dp),
  )
  LaunchedEffect(interactionSource) {
    interactionSource.interactions.collect { interaction ->
      if (interaction is PressInteraction.Release || interaction is PressInteraction.Cancel) {
        isPressed = false
      }
    }
  }
}

@Composable
@ReadOnlyComposable
private fun minutes(time: Duration): String {
  val minutes = time.inWholeMinutes.toInt()
  return pluralStringResource(StringsR.plurals.duration_minutes, minutes, minutes)
}
