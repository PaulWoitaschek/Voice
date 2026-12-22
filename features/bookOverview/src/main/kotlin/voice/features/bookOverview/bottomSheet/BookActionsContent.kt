@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.bookOverview.bottomSheet

import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import coil3.compose.AsyncImage
import java.text.NumberFormat
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.audiobookshelf.download.WaitingFor
import voice.core.data.BookCategory
import voice.core.strings.R as StringsR
import voice.core.ui.MorphShape
import voice.core.ui.R as UiR
import voice.core.ui.ShapedIcon
import voice.core.ui.bookText
import voice.core.ui.drawConfetti
import voice.core.ui.entrance
import voice.core.ui.rememberConfettiState
import voice.core.ui.rememberCoverThumbnailRequest
import voice.core.ui.rememberEntranceState
import voice.core.ui.segmentedShape
import voice.features.bookOverview.overview.BookOverviewItemViewState
import voice.features.bookOverview.overview.nameRes
import voice.features.bookOverview.views.CoverShape

private val EditItems =
  listOf(
    BottomSheetItem.Download,
    BottomSheetItem.StopDownload,
    BottomSheetItem.RetryDownload,
    BottomSheetItem.RemoveDownload,
    BottomSheetItem.RefreshFeed,
    BottomSheetItem.ReplaceFeedLink,
    BottomSheetItem.Select,
    BottomSheetItem.Edit,
    BottomSheetItem.InternetCover,
    BottomSheetItem.FileCover,
    BottomSheetItem.SplitOrJoin,
    BottomSheetItem.Hide,
    BottomSheetItem.Show,
  )

/** product: The order a book moves through, so the picker reads like a timeline. */
private val StatusOrder =
  listOf(
    BookCategory.NOT_STARTED,
    BookCategory.CURRENT,
    BookCategory.FINISHED,
  )

@Composable
internal fun BookActionsContent(
  book: BookOverviewItemViewState,
  source: BookSource?,
  download: BookDownloadState?,
  bookSize: Long,
  needsSdCard: Boolean,
  category: BookCategory,
  items: List<BottomSheetItem>,
  feedRefresh: FeedRefresh,
  onItemClick: (BottomSheetItem) -> Unit,
  onStatusChange: (BookCategory) -> Unit,
  modifier: Modifier = Modifier,
) {
  val entrance = rememberEntranceState()
  Column(
    modifier =
      modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp)
        .padding(bottom = 24.dp),
  ) {
    BookHeader(
      book = book,
      source = source,
      modifier = Modifier.entrance(entrance, 0).padding(horizontal = 8.dp),
    )
    Spacer(Modifier.height(24.dp))
    StatusPicker(
      current = category,
      onSelect = onStatusChange,
      modifier = Modifier.entrance(entrance, 1),
    )
    val edits = EditItems.filter { it in items }
    if (edits.isNotEmpty()) {
      Spacer(Modifier.height(20.dp))
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        edits.forEachIndexed { index, item ->
          ActionRow(
            item = item,
            style = item.style(),
            shape = segmentedShape(index, edits.size),
            onClick = { onItemClick(item) },
            modifier = Modifier.entrance(entrance, 2 + index),
            supportingText = item.supportingText(download, bookSize, needsSdCard, feedRefresh),
            loading = item == BottomSheetItem.RefreshFeed && feedRefresh == FeedRefresh.Loading,
            progress =
              (download as? BookDownloadState.Downloading)?.progress?.takeIf {
                item == BottomSheetItem.StopDownload
              },
          )
        }
      }
    }
    // product: the action that takes the book away stands apart. Only the one without an undo
    // warns.
    val leave =
      listOf(BottomSheetItem.DeleteBook, BottomSheetItem.RemoveFromLibrary).firstOrNull {
        it in items
      }
    if (leave != null) {
      Spacer(Modifier.height(12.dp))
      ActionRow(
        item = leave,
        style = leave.style(),
        shape = MaterialTheme.shapes.largeIncreased,
        onClick = { onItemClick(leave) },
        modifier = Modifier.entrance(entrance, 2 + edits.size),
        titleColor =
          if (leave == BottomSheetItem.DeleteBook) MaterialTheme.colorScheme.error
          else MaterialTheme.colorScheme.onSurface,
      )
    }
  }
}

@Composable
private fun BookHeader(
  book: BookOverviewItemViewState,
  source: BookSource?,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val percentFormat = remember { NumberFormat.getPercentInstance() }
  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    AsyncImage(
      modifier = Modifier.size(88.dp).clip(CoverShape),
      model = rememberCoverThumbnailRequest(book.cover),
      placeholder = ColorPainter(colors.surfaceContainerHighest),
      error = painterResource(id = UiR.drawable.album_art),
      contentScale = ContentScale.Crop,
      contentDescription = null,
    )
    Spacer(Modifier.width(16.dp))
    Column(Modifier.weight(1F)) {
      Text(
        text = book.name,
        style = MaterialTheme.typography.titleLargeEmphasized.bookText(),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      if (book.author != null) {
        Text(
          text = book.author,
          style = MaterialTheme.typography.bodyMedium.bookText(),
          color = colors.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (source != null) {
        Spacer(Modifier.height(4.dp))
        SourceLine(source)
      }
      Spacer(Modifier.height(10.dp))
      LinearWavyProgressIndicator(
        progress = { book.progress },
        modifier = Modifier.fillMaxWidth(),
        color = colors.primary,
        trackColor = colors.primary.copy(alpha = 0.2F),
        amplitude = { 0F },
      )
      Spacer(Modifier.height(6.dp))
      Row {
        Text(
          modifier = Modifier.weight(1F),
          text =
            stringResource(
              StringsR.string.playback_book_progress_read,
              percentFormat.format(book.progress.toDouble()),
            ),
          style = MaterialTheme.typography.labelMediumEmphasized,
          color = colors.primary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(8.dp))
        Text(
          text = book.time.label,
          style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
          color = colors.onSurfaceVariant,
          maxLines = 1,
          softWrap = false,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun sourceText(name: String, download: BookSource.Download): String =
  when (download) {
    BookSource.Download.None -> name
    BookSource.Download.Done -> stringResource(StringsR.string.book_source_server_downloaded, name)
  }

@Composable
private fun SourceLine(source: BookSource) {
  val (icon, text) =
    when (source) {
      BookSource.Device ->
        UiR.drawable.ic_smartphone to stringResource(StringsR.string.book_source_device)
      is BookSource.Server -> UiR.drawable.ic_dns to sourceText(source.name, source.download)
      is BookSource.AudioSeries ->
        UiR.drawable.ic_cloud to
          sourceText(stringResource(StringsR.string.book_source_audio_series), source.download)
      is BookSource.RssFeed ->
        UiR.drawable.ic_rss_feed to
          sourceText(stringResource(StringsR.string.rss_source), source.download)
    }
  Row(verticalAlignment = Alignment.CenterVertically) {
    Icon(
      painter = painterResource(icon),
      contentDescription = null,
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.size(16.dp),
    )
    Spacer(Modifier.width(6.dp))
    Text(
      text = text,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private class StatusStyle(
  @DrawableRes val icon: Int,
  val shape: RoundedPolygon,
  val tile: Color,
  val blob: Color,
  val onBlob: Color,
)

@Composable
private fun BookCategory.style(): StatusStyle {
  val colors = MaterialTheme.colorScheme
  return when (this) {
    BookCategory.NOT_STARTED ->
      StatusStyle(
        icon = UiR.drawable.ic_hourglass_empty,
        shape = MaterialShapes.Cookie6Sided,
        tile = colors.secondaryContainer,
        blob = colors.secondary,
        onBlob = colors.onSecondary,
      )
    BookCategory.CURRENT ->
      StatusStyle(
        icon = UiR.drawable.ic_headphones,
        shape = MaterialShapes.Sunny,
        tile = colors.primaryContainer,
        blob = colors.primary,
        onBlob = colors.onPrimary,
      )
    BookCategory.FINISHED ->
      StatusStyle(
        icon = UiR.drawable.ic_check,
        shape = MaterialShapes.SoftBurst,
        tile = colors.tertiaryContainer,
        blob = colors.tertiary,
        onBlob = colors.onTertiary,
      )
  }
}

@Composable
private fun StatusPicker(
  current: BookCategory,
  onSelect: (BookCategory) -> Unit,
  modifier: Modifier = Modifier,
) {
  var selected by remember(current) { mutableStateOf(current) }
  val haptics = LocalHapticFeedback.current
  Row(
    modifier = modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    StatusOrder.forEach { category ->
      StatusTile(
        category = category,
        selected = category == selected,
        onClick = {
          if (category != selected) {
            selected = category
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            onSelect(category)
          }
        },
        modifier = Modifier.weight(1F).fillMaxHeight(),
      )
    }
  }
}

@Composable
private fun StatusTile(
  category: BookCategory,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val style = category.style()
  val morph = remember(style.shape) { Morph(MaterialShapes.Circle, style.shape) }
  val progress by
    animateFloatAsState(
      targetValue = if (selected) 1F else 0F,
      animationSpec = spring(dampingRatio = 0.5F, stiffness = Spring.StiffnessMediumLow),
      label = "statusMorph",
    )
  val tileColor by
    animateColorAsState(
      if (selected) style.tile else colors.surfaceContainerHigh,
      label = "statusTile",
    )
  val blobColor by
    animateColorAsState(
      if (selected) style.blob else colors.surfaceContainerHighest,
      label = "statusBlob",
    )
  val iconColor by
    animateColorAsState(
      if (selected) style.onBlob else colors.onSurfaceVariant,
      label = "statusIcon",
    )
  val confetti = rememberConfettiState()
  val confettiColors =
    listOf(colors.primary, colors.secondary, colors.tertiary, colors.tertiaryContainer)
  val squish = remember { Animatable(1F) }
  val scope = rememberCoroutineScope()
  val interactionSource = remember { MutableInteractionSource() }
  val pressed by interactionSource.collectIsPressedAsState()
  val pressScale by
    animateFloatAsState(
      targetValue = if (pressed) 0.94F else 1F,
      animationSpec = spring(dampingRatio = 0.5F, stiffness = Spring.StiffnessMedium),
      label = "statusPress",
    )
  Column(
    modifier =
      modifier
        .graphicsLayer {
          scaleX = pressScale * squish.value
          scaleY = pressScale * squish.value
        }
        .background(tileColor, MaterialTheme.shapes.largeIncreased)
        // ux: unclipped, so the confetti of a finished book can fly beyond the tile. The squish is
        // the feedback.
        .selectable(
          selected = selected,
          interactionSource = interactionSource,
          indication = null,
          role = Role.RadioButton,
          onClick = {
            onClick()
            if (category == BookCategory.FINISHED) confetti.burst()
            scope.launch {
              squish.snapTo(0.9F)
              squish.animateTo(1F, spring(dampingRatio = 0.3F, stiffness = Spring.StiffnessMedium))
            }
          },
        )
        .padding(horizontal = 8.dp, vertical = 14.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(
      modifier =
        Modifier.size(52.dp).drawWithContent {
          drawContent()
          drawConfetti(
            state = confetti,
            center = center,
            radius = size.minDimension / 2,
            colors = confettiColors,
          )
        },
      contentAlignment = Alignment.Center,
    ) {
      Box(
        Modifier.matchParentSize()
          .graphicsLayer { rotationZ = progress * 30F }
          .background(blobColor, MorphShape(morph, progress)),
      )
      Icon(
        painter = painterResource(style.icon),
        contentDescription = null,
        tint = iconColor,
        modifier = Modifier.size(24.dp),
      )
    }
    Spacer(Modifier.height(8.dp))
    Text(
      text = stringResource(category.nameRes),
      style =
        if (selected) MaterialTheme.typography.labelLargeEmphasized
        else MaterialTheme.typography.labelLarge,
      color = if (selected) colors.onSurface else colors.onSurfaceVariant,
      textAlign = TextAlign.Center,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

internal class ActionStyle(
  val shape: RoundedPolygon,
  val container: Color,
  val content: Color,
)

@Composable
internal fun BottomSheetItem.style(): ActionStyle {
  val colors = MaterialTheme.colorScheme
  return when (this) {
    BottomSheetItem.Edit ->
      ActionStyle(MaterialShapes.Pentagon, colors.secondaryContainer, colors.onSecondaryContainer)
    BottomSheetItem.InternetCover ->
      ActionStyle(MaterialShapes.Clover4Leaf, colors.tertiaryContainer, colors.onTertiaryContainer)
    BottomSheetItem.FileCover ->
      ActionStyle(MaterialShapes.Cookie4Sided, colors.primaryContainer, colors.onPrimaryContainer)
    BottomSheetItem.Hide,
    BottomSheetItem.Show ->
      ActionStyle(MaterialShapes.Ghostish, colors.secondaryContainer, colors.onSecondaryContainer)
    BottomSheetItem.Select ->
      ActionStyle(MaterialShapes.Clover8Leaf, colors.primaryContainer, colors.onPrimaryContainer)
    BottomSheetItem.RefreshFeed,
    BottomSheetItem.ReplaceFeedLink,
    BottomSheetItem.SplitOrJoin ->
      ActionStyle(MaterialShapes.Flower, colors.tertiaryContainer, colors.onTertiaryContainer)
    BottomSheetItem.DeleteBook ->
      ActionStyle(MaterialShapes.Cookie9Sided, colors.errorContainer, colors.onErrorContainer)
    BottomSheetItem.Download,
    BottomSheetItem.StopDownload,
    BottomSheetItem.RetryDownload ->
      ActionStyle(MaterialShapes.Sunny, colors.primaryContainer, colors.onPrimaryContainer)
    BottomSheetItem.RemoveDownload ->
      ActionStyle(MaterialShapes.Sunny, colors.surfaceContainerHighest, colors.onSurfaceVariant)
    BottomSheetItem.RemoveFromLibrary ->
      ActionStyle(
        MaterialShapes.Cookie9Sided,
        colors.surfaceContainerHighest,
        colors.onSurfaceVariant,
      )
    BottomSheetItem.BookCategoryMarkAsNotStarted ->
      ActionStyle(
        MaterialShapes.Cookie6Sided,
        colors.secondaryContainer,
        colors.onSecondaryContainer,
      )
    BottomSheetItem.BookCategoryMarkAsCurrent ->
      ActionStyle(MaterialShapes.Sunny, colors.primaryContainer, colors.onPrimaryContainer)
    BottomSheetItem.BookCategoryMarkAsCompleted ->
      ActionStyle(MaterialShapes.SoftBurst, colors.tertiaryContainer, colors.onTertiaryContainer)
  }
}

@Composable
internal fun ActionRow(
  item: BottomSheetItem,
  style: ActionStyle,
  shape: Shape,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  title: String = stringResource(item.titleRes),
  titleColor: Color = MaterialTheme.colorScheme.onSurface,
  supportingText: String? = null,
  loading: Boolean = false,
  progress: Float? = null,
) {
  val interactionSource = remember { MutableInteractionSource() }
  val pressed by interactionSource.collectIsPressedAsState()
  val rotation by
    animateFloatAsState(
      targetValue = if (pressed) 45F else 0F,
      animationSpec = spring(dampingRatio = 0.4F, stiffness = Spring.StiffnessMediumLow),
      label = "actionIconRotation",
    )
  Surface(
    onClick = onClick,
    enabled = !loading,
    modifier = modifier.fillMaxWidth(),
    shape = shape,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    interactionSource = interactionSource,
  ) {
    Row(
      modifier = Modifier.heightIn(min = 68.dp).padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(contentAlignment = Alignment.Center) {
        ShapedIcon(
          icon = item.icon,
          shape = style.shape,
          containerColor = style.container,
          contentColor = style.content,
          size = if (progress != null) 36.dp else 44.dp,
          shapeRotation = rotation,
        )
        if (progress != null) {
          val animatedProgress by animateFloatAsState(progress, label = "downloadProgress")
          CircularProgressIndicator(
            progress = { animatedProgress },
            modifier = Modifier.size(48.dp),
            strokeWidth = 3.dp,
          )
        }
      }
      Spacer(Modifier.width(16.dp))
      Column(Modifier.weight(1F)) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium.copy(hyphens = Hyphens.Auto),
          color = titleColor,
        )
        if (supportingText != null) {
          Text(
            text = supportingText,
            modifier =
              if (item == BottomSheetItem.RefreshFeed)
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
              else Modifier,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      Spacer(Modifier.width(8.dp))
      if (loading) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp))
      } else {
        Icon(
          painter = painterResource(UiR.drawable.ic_chevron_right),
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun BottomSheetItem.supportingText(
  download: BookDownloadState?,
  bookSize: Long,
  needsSdCard: Boolean,
  feedRefresh: FeedRefresh,
): String? {
  val context = LocalContext.current
  return when (this) {
    BottomSheetItem.RefreshFeed ->
      when (feedRefresh) {
        FeedRefresh.Idle,
        FeedRefresh.Loading -> null
        FeedRefresh.Success -> stringResource(StringsR.string.rss_refresh_success)
        FeedRefresh.Failed -> stringResource(StringsR.string.rss_refresh_failed)
      }
    BottomSheetItem.Download ->
      bookSize.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) }
    BottomSheetItem.StopDownload -> {
      val downloading = download as? BookDownloadState.Downloading ?: return null
      when (downloading.waitingFor) {
        WaitingFor.Wifi -> stringResource(StringsR.string.book_download_waiting_for_wifi)
        WaitingFor.Connection ->
          stringResource(StringsR.string.book_download_waiting_for_connection)
        null ->
          if (downloading.totalBytes > 0) {
            stringResource(
              StringsR.string.book_download_progress,
              Formatter.formatShortFileSize(context, downloading.downloadedBytes),
              Formatter.formatShortFileSize(context, downloading.totalBytes),
            )
          } else {
            NumberFormat.getPercentInstance().format(downloading.progress)
          }
      }
    }
    BottomSheetItem.RetryDownload ->
      stringResource(
        if (needsSdCard) StringsR.string.book_download_needs_sd_card
        else StringsR.string.book_download_failed,
      )
    BottomSheetItem.RemoveDownload ->
      (download as? BookDownloadState.Downloaded)?.let {
        stringResource(
          StringsR.string.audiobookshelf_settings_downloads_used,
          Formatter.formatShortFileSize(context, it.bytes),
        )
      }
    else -> null
  }
}
