@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.folderPicker.findBooks

import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue.Expanded
import androidx.compose.material3.SheetValue.Hidden
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.navigation3.runtime.NavEntry
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import voice.core.common.rootGraphAs
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.features.folderPicker.selectType.BookInitial
import voice.features.folderPicker.selectType.ReviewActions
import voice.features.folderPicker.selectType.ReviewHeader
import voice.features.folderPicker.selectType.ReviewItemModifier
import voice.features.folderPicker.selectType.ReviewScaffold
import voice.features.folderPicker.selectType.formatDuration
import voice.navigation.Destination
import voice.navigation.NavEntryProvider
import voice.navigation.Origin

@ContributesTo(AppScope::class)
interface FindBooksGraph {
  val findBooksViewModelFactory: FindBooksViewModel.Factory
}

@BindingContainer
@ContributesTo(AppScope::class)
object FindBooksProvider {

  @Provides
  @IntoSet
  fun findBooksNavEntryProvider(): NavEntryProvider<*> =
    NavEntryProvider<Destination.FindBooks> { key ->
      NavEntry(key) {
        FindBooks(uri = key.uri, origin = key.origin, added = key.added, focus = key.focus)
      }
    }
}

@Composable
private fun FindBooks(
  uri: Uri,
  origin: Origin,
  added: Boolean,
  focus: Uri?,
) {
  val context = LocalContext.current
  val viewModel =
    retain(uri.toString(), origin.name, added, focus.toString()) {
      rootGraphAs<FindBooksGraph>()
        .findBooksViewModelFactory
        .create(
          uri = uri,
          origin = origin,
          documentFile = DocumentFile.fromTreeUri(context, uri)!!,
          added = added,
          focus = focus,
        )
    }
  val viewState = viewModel.viewState()
  // back from fixing a folder that is being added shows its books again
  BackHandler(enabled = viewState.fixing && !viewState.editing, onBack = viewModel::onCloseClick)
  FindBooks(
    viewState = viewState,
    onRowClick = viewModel::onRowClick,
    onBooksVisible = viewModel::onBooksVisible,
    onSplit = viewModel::split,
    onJoin = viewModel::join,
    onJoinAll = viewModel::joinAll,
    onShowMore = viewModel::onShowMore,
    onAddClick = viewModel::add,
    onFixClick = viewModel::onFixClick,
    onDoneClick = viewModel::onDoneClick,
    onBackClick = viewModel::onCloseClick,
  )
  val sheet = viewState.sheet
  if (sheet != null) {
    SplitOrJoinSheet(
      sheet = sheet,
      onConfirm = {
        val folder = sheet.folder
        if (sheet is FindBooksViewState.Sheet.Split) viewModel.split(folder)
        else viewModel.join(folder)
      },
      onDismiss = viewModel::onSheetDismiss,
    )
  }
  if (viewState.confirmSave) {
    ConfirmSaveSheet(onConfirm = viewModel::add, onDismiss = viewModel::onConfirmSaveDismiss)
  }
}

@Composable
private fun FindBooks(
  viewState: FindBooksViewState,
  onRowClick: (FindBooksViewState.Entry) -> Unit,
  onBooksVisible: (Set<Uri>) -> Unit,
  onSplit: (Uri) -> Unit,
  onJoin: (Uri) -> Unit,
  onJoinAll: () -> Unit,
  onShowMore: (FindBooksViewState.More) -> Unit,
  onAddClick: () -> Unit,
  onFixClick: () -> Unit,
  onDoneClick: () -> Unit,
  onBackClick: () -> Unit,
) {
  // a folder that is being added is added from its books, and fixing leads back to them
  val done = viewState.fixing && !viewState.editing
  ReviewScaffold(
    onboarding = viewState.onboarding,
    onBackClick = onBackClick,
    actions = {
      ReviewActions(
        loading = viewState.loading,
        bookCount = viewState.bookCount,
        editing = viewState.editing,
        onAddClick = if (done) onDoneClick else onAddClick,
        onChangeClick = null,
        onChooseAnotherFolder = onBackClick,
        primaryText = stringResource(StringsR.string.common_action_done).takeIf { done },
        onFixClick = onFixClick.takeIf { !viewState.fixing },
        surface =
          if (viewState.rows.isEmpty()) MaterialTheme.colorScheme.surface else treeTones().sheet,
      )
    },
  ) { contentPadding ->
    Tree(
      contentPadding = contentPadding,
      viewState = viewState,
      onRowClick = onRowClick,
      onBooksVisible = onBooksVisible,
      onSplit = onSplit,
      onJoin = onJoin,
      onJoinAll = onJoinAll,
      onShowMore = onShowMore,
    )
  }
}

@Composable
private fun Tree(
  contentPadding: PaddingValues,
  viewState: FindBooksViewState,
  onRowClick: (FindBooksViewState.Entry) -> Unit,
  onBooksVisible: (Set<Uri>) -> Unit,
  onSplit: (Uri) -> Unit,
  onJoin: (Uri) -> Unit,
  onJoinAll: () -> Unit,
  onShowMore: (FindBooksViewState.More) -> Unit,
) {
  val listState = rememberLazyListState()
  // tells which books are on screen, so only those are read
  val rows by rememberUpdatedState(viewState.rows)
  LaunchedEffect(listState) {
    snapshotFlow {
      listState.layoutInfo.visibleItemsInfo.mapNotNullTo(mutableSetOf()) { item ->
        (rows.getOrNull(item.index - ROW_ITEM) as? FindBooksViewState.Entry)
          ?.takeIf { it.content !is FindBooksViewState.Content.Books }
          ?.uri
      }
    }
      .collect { onBooksVisible(it) }
  }
  val highlight = remember { Animatable(0F) }
  var focused by rememberSaveable { mutableStateOf(false) }
  val focusedRow = viewState.focusedRow
  LaunchedEffect(focusedRow) {
    if (focusedRow != null && !focused) {
      focused = true
      // the header comes first, and a row above stays in sight so the place is clear
      listState.scrollToItem(focusedRow + ROW_ITEM - 1)
      highlight.snapTo(1F)
      highlight.animateTo(0F, tween(durationMillis = 600, delayMillis = 1200))
    }
  }
  val highlightColor = MaterialTheme.colorScheme.primary
  val panels = remember(viewState.rows) { viewState.rows.panels() }
  val tones = treeTones()
  val hasRows = viewState.rows.isNotEmpty()
  // the list at its top has nothing to fade, and the title stays at full strength
  val fadeTop by remember { derivedStateOf { listState.canScrollBackward } }
  LazyColumn(
    state = listState,
    // the top bar has no background, so the rows end below it and don't scroll through it. A short
    // fade softens that edge.
    modifier =
      Modifier.fillMaxSize()
        .padding(top = contentPadding.calculateTopPadding())
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        // The rows lie on one sheet that starts below the header and scrolls with them, so the
        // stars of the background stay with the header and never show between the rows.
        .drawBehind {
          if (!hasRows) return@drawBehind
          val first = listState.layoutInfo.visibleItemsInfo.firstOrNull() ?: return@drawBehind
          val top =
            if (first.index >= SHEET_ITEM) {
              -SheetCorner.toPx()
            } else {
              listState.layoutInfo.visibleItemsInfo
                .find { it.index == SHEET_ITEM }
                ?.offset
                ?.toFloat() ?: return@drawBehind
            }
          drawRoundRect(
            color = tones.sheet,
            topLeft = Offset(0F, top),
            size = Size(size.width, size.height - top + SheetCorner.toPx()),
            cornerRadius = CornerRadius(SheetCorner.toPx()),
          )
        }
        .drawWithContent {
          drawContent()
          if (fadeTop) {
            drawRect(
              brush =
                Brush.verticalGradient(
                  0F to Color.Transparent,
                  1F to Color.Black,
                  endY = TopFade.toPx(),
                ),
              blendMode = BlendMode.DstIn,
            )
          }
        },
    contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item(key = "header") {
      ReviewHeader(
        loading = viewState.loading,
        folderName = viewState.folderName,
        bookCount = viewState.bookCount,
        // the hint tells how to split and join, so it shows only where the rows offer that
        subtitle =
          if (viewState.fixing) {
            stringResource(
              if (viewState.buttons) StringsR.string.folder_review_hint_buttons
              else StringsR.string.folder_review_hint_tap,
            )
          } else {
            null
          },
        modifier = ReviewItemModifier,
      )
    }
    if (viewState.loading) {
      item(key = "loading") {
        LoadingIndicator(Modifier.size(64.dp))
      }
    } else {
      if (hasRows) {
        item(key = "sheetTop") {
          Spacer(Modifier.height(16.dp))
        }
      }
      // keyed, so a row keeps its height when rows above it come and go
      itemsIndexed(
        items = viewState.rows,
        key = { _, row ->
          when (row) {
            is FindBooksViewState.Entry -> row.uri.toString()
            is FindBooksViewState.More -> "more:${row.folder}"
          }
        },
      ) { index, row ->
        val modifier =
          ReviewItemModifier.folderPanels(
              panels = panels[index],
              tones = tones.panels,
              flush = row is FindBooksViewState.More,
            )
            .padding(bottom = if (row is FindBooksViewState.More) 0.dp else 2.dp)
            .then(
              if (index == focusedRow) {
                // shows for a moment which row the library opened the folder for
                Modifier.drawWithContent {
                  drawContent()
                  drawRoundRect(
                    color = highlightColor.copy(alpha = highlight.value),
                    cornerRadius = CornerRadius(cardCorner(panels[index].level).toPx()),
                    style = Stroke(width = 3.dp.toPx()),
                  )
                }
              } else {
                Modifier
              },
            )
        when (row) {
          is FindBooksViewState.Entry ->
            EntryRow(
              entry = row,
              index = index,
              cardColor = tones.card,
              // the heading sits on the edge of its panel, the cards in it one inset further in
              headingInset = if (panels[index].level <= MAX_PANELS) PanelInset else 0.dp,
              headingTop = headingTop(panels[index].level),
              cardShape = RoundedCornerShape(cardCorner(panels[index].level)),
              buttons = viewState.buttons,
              onClick = { onRowClick(row) },
              onAction = {
                when (row.action) {
                  FindBooksViewState.Action.Split -> onSplit(row.uri)
                  FindBooksViewState.Action.Join -> onJoin(row.uri)
                  null -> {}
                }
              },
              modifier = modifier,
            )
          is FindBooksViewState.More ->
            TextButton(onClick = { onShowMore(row) }, modifier = modifier) {
              Text(
                pluralStringResource(
                  StringsR.plurals.folder_review_show_more,
                  row.count,
                  row.count,
                ),
              )
            }
        }
      }
      if (viewState.joinAll) {
        item(key = "joinAll") {
          TextButton(onClick = onJoinAll, modifier = ReviewItemModifier.padding(top = 8.dp)) {
            Text(stringResource(StringsR.string.folder_review_join_all))
          }
        }
      }
    }
    item(key = "bottomSpace") {
      Spacer(Modifier.height(24.dp))
    }
  }
}

private val TopFade = 8.dp
private val SheetCorner = 28.dp

// the item of the list where the sheet starts, after the header
private const val SHEET_ITEM = 1

// the item of the first row, after the top of the sheet
private const val ROW_ITEM = SHEET_ITEM + 1

private class TreeTones(
  val sheet: Color,
  // from the outermost folder in
  val panels: List<Color>,
  val card: Color,
)

/**
 * The sheet has a tint of the primary color, and each folder is a deeper step of that tint. The
 * book cards are the one tone that stands apart from all of them: nearly white in light, and in
 * dark a tone raised above the deepest folder.
 */
@Composable
private fun treeTones(): TreeTones {
  val colors = MaterialTheme.colorScheme
  fun tinted(
    base: Color,
    alpha: Float,
  ) = colors.primary.copy(alpha = alpha).compositeOver(base)
  return if (colors.surface.luminance() < 0.5F) {
    TreeTones(
      sheet = tinted(colors.surface, 0.06F),
      panels = listOf(0.14F, 0.22F, 0.30F).map { tinted(colors.surface, it) },
      card = tinted(colors.surfaceBright, 0.30F),
    )
  } else {
    TreeTones(
      sheet = tinted(colors.surface, 0.16F),
      panels = listOf(0.25F, 0.33F, 0.40F).map { tinted(colors.surface, it) },
      // a pure white card is harsh on the tinted sheet
      card = tinted(colors.surfaceContainerLowest, 0.06F),
    )
  }
}

@Composable
private fun EntryRow(
  entry: FindBooksViewState.Entry,
  index: Int,
  cardColor: Color,
  headingInset: Dp,
  headingTop: Dp,
  cardShape: Shape,
  buttons: Boolean,
  onClick: () -> Unit,
  onAction: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val action = entry.action
  val trailing: @Composable () -> Unit = {
    when {
      action == null -> {}
      buttons -> {
        Spacer(Modifier.size(12.dp))
        FilledTonalButton(onClick = onAction, shapes = ButtonDefaults.shapes()) {
          Text(stringResource(action.label()))
        }
      }
      // tells what a tap on the row does. The row is the tap target, so this is no button.
      else -> {
        Spacer(Modifier.size(12.dp))
        Text(
          text = stringResource(action.label()),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
          maxLines = 1,
          softWrap = false,
        )
      }
    }
  }
  val tap = !buttons && action != null
  if (entry.content is FindBooksViewState.Content.Books) {
    FolderHeading(
      entry = entry,
      inset = headingInset,
      top = headingTop,
      onClick = onClick.takeIf { tap },
      modifier = modifier,
      trailing = trailing,
    )
  } else {
    BookCard(
      entry = entry,
      index = index,
      color = cardColor,
      shape = cardShape,
      onClick = onClick.takeIf { tap },
      modifier = modifier,
      trailing = trailing,
    )
  }
}

// the books are what this screen is about, so they are the cards
@Composable
private fun BookCard(
  entry: FindBooksViewState.Entry,
  index: Int,
  color: Color,
  shape: Shape,
  onClick: (() -> Unit)?,
  modifier: Modifier = Modifier,
  trailing: @Composable () -> Unit,
) {
  // A long file name can turn into a short title once the book is read. The card keeps the height
  // it had, so the rows below it don't jump.
  var minHeight by remember { mutableIntStateOf(0) }
  val density = LocalDensity.current
  val content: @Composable () -> Unit = {
    Row(
      modifier =
        Modifier.onSizeChanged { if (it.height > minHeight) minHeight = it.height }
          .heightIn(min = with(density) { minHeight.toDp() })
          .padding(horizontal = CardPadding, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BookInitial(name = entry.preview?.name ?: entry.name, index = index, vivid = true)
      Spacer(Modifier.size(CardPadding))
      Column(Modifier.weight(1F)) {
        // the name and details the library will show replace the file's once the book is read
        Text(
          text = entry.preview?.name ?: entry.name,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        // One line before and after, so the row keeps its height. When the line is too long, the
        // number of files goes first, as a cut-off number tells nothing.
        val details = entry.details(withFiles = true)
        var tooLong by remember(details) { mutableStateOf(false) }
        Text(
          text = if (tooLong) entry.details(withFiles = false) else details,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          onTextLayout = { if (it.hasVisualOverflow) tooLong = true },
        )
      }
      trailing()
    }
  }
  if (onClick != null) {
    Surface(onClick = onClick, modifier = modifier, shape = shape, color = color, content = content)
  } else {
    Surface(modifier = modifier, shape = shape, color = color, content = content)
  }
}

// The rounder the top of a panel, the more room its heading needs to clear the corners.
private fun headingTop(level: Int): Dp =
  when (level) {
    1 -> 14.dp
    2 -> 12.dp
    else -> 10.dp
  }

private val CardPadding = 16.dp
private val InitialSize = 44.dp

/**
 * A folder is structure, so it is a quiet heading above its rows and no card. It shares the lines
 * of the cards below it: the icon is centered on their initials, the name starts with their titles,
 * and the action ends with theirs. [inset] is how far those cards are in from the heading.
 */
@Composable
private fun FolderHeading(
  entry: FindBooksViewState.Entry,
  inset: Dp,
  top: Dp,
  onClick: (() -> Unit)?,
  modifier: Modifier = Modifier,
  trailing: @Composable () -> Unit,
) {
  Row(
    modifier =
      modifier
        .clip(MaterialTheme.shapes.small)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .semantics(mergeDescendants = true) {}
        .padding(start = inset + CardPadding, end = inset + CardPadding, top = top, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(InitialSize), contentAlignment = Alignment.Center) {
      Icon(
        painter = painterResource(UiR.drawable.ic_folder),
        contentDescription = null,
        modifier = Modifier.size(22.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Spacer(Modifier.size(CardPadding))
    // two lines like a card, in smaller type, so the count never wraps into the name
    Column(Modifier.weight(1F)) {
      Text(
        text = entry.name,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = entry.content.label(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    trailing()
  }
}

// "Matt Dinniman · 14 hr, 24 min · 1 audio file" once the book is read
@Composable
private fun FindBooksViewState.Entry.details(withFiles: Boolean): String {
  val preview = preview ?: return content.label()
  val files = (content as? FindBooksViewState.Content.Book)?.chapters ?: 1
  return listOfNotNull(
      preview.author,
      formatDuration(preview.duration),
      pluralStringResource(StringsR.plurals.folder_type_file_count, files, files).takeIf {
        withFiles
      },
    )
    .joinToString(separator = " · ")
}

private fun FindBooksViewState.Action.label(): Int =
  when (this) {
    FindBooksViewState.Action.Split -> StringsR.string.book_split_confirm_action
    FindBooksViewState.Action.Join -> StringsR.string.series_join_confirm_action
  }

@Composable
private fun FindBooksViewState.Content.label(): String =
  when (this) {
    FindBooksViewState.Content.File ->
      pluralStringResource(StringsR.plurals.folder_type_file_count, 1, 1)
    is FindBooksViewState.Content.Book ->
      pluralStringResource(StringsR.plurals.folder_review_chapter_count, chapters, chapters)
    is FindBooksViewState.Content.Books -> {
      val books = pluralStringResource(StringsR.plurals.folder_mode_book_count, count, count)
      if (series) "${stringResource(StringsR.string.book_edit_series_label)} · $books" else books
    }
  }

private val FindBooksViewState.Sheet.folder: Uri
  get() =
    when (this) {
      is FindBooksViewState.Sheet.Split -> uri
      is FindBooksViewState.Sheet.Join -> uri
    }

// The tap variant: what a tap on a row offers, with what it leads to.
@Composable
private fun SplitOrJoinSheet(
  sheet: FindBooksViewState.Sheet,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState =
      rememberBottomSheetState(initialValue = Hidden, enabledValues = setOf(Hidden, Expanded)),
  ) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
      Text(text = sheet.name, style = MaterialTheme.typography.headlineSmallEmphasized)
      Spacer(Modifier.height(8.dp))
      Text(
        text =
          when (sheet) {
            is FindBooksViewState.Sheet.Split -> {
              val names = sheet.books.take(3).joinToString(separator = ", ")
              stringResource(
                StringsR.string.folder_review_split_result,
                if (sheet.books.size > 3) "$names, …" else names,
              )
            }
            is FindBooksViewState.Sheet.Join ->
              pluralStringResource(
                StringsR.plurals.folder_review_join_result,
                sheet.books,
                sheet.books,
                sheet.chapters,
              )
          },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Spacer(Modifier.height(24.dp))
      Button(
        onClick = onConfirm,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
      ) {
        Text(
          when (sheet) {
            is FindBooksViewState.Sheet.Split ->
              // one folder can hold several books, so its number would say the wrong thing
              if (sheet.books.size == 1) {
                stringResource(StringsR.string.book_split_confirm_action)
              } else {
                pluralStringResource(
                  StringsR.plurals.book_split_action,
                  sheet.books.size,
                  sheet.books.size,
                )
              }
            is FindBooksViewState.Sheet.Join -> stringResource(StringsR.string.series_join_action)
          },
        )
      }
    }
  }
}

@Composable
private fun ConfirmSaveSheet(
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState =
      rememberBottomSheetState(initialValue = Hidden, enabledValues = setOf(Hidden, Expanded)),
  ) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
      Text(
        text = stringResource(StringsR.string.series_join_confirm_text),
        style = MaterialTheme.typography.bodyLarge,
      )
      Spacer(Modifier.height(24.dp))
      Button(
        onClick = onConfirm,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
      ) {
        Text(stringResource(StringsR.string.common_action_save))
      }
      Spacer(Modifier.height(8.dp))
      OutlinedButton(
        onClick = onDismiss,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
      ) {
        Text(stringResource(StringsR.string.common_dialog_cancel))
      }
    }
  }
}

@PreviewLightDark
@Preview(heightDp = 1500, name = "all rows")
@Preview(heightDp = 1500, name = "all rows, dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun FindBooksTapPreview() {
  FindBooksPreview(buttons = false)
}

@PreviewLightDark
@Composable
private fun FindBooksViewingPreview() {
  FindBooksPreview(buttons = false, fixing = false)
}

@Preview
@Composable
private fun FindBooksButtonsPreview() {
  FindBooksPreview(buttons = true)
}

@Composable
private fun FindBooksPreview(
  buttons: Boolean,
  fixing: Boolean = true,
) {
  fun entry(
    name: String,
    depth: Int,
    content: FindBooksViewState.Content,
    action: FindBooksViewState.Action? = null,
  ) = FindBooksViewState.Entry(Uri.EMPTY, name, depth, content, action.takeIf { fixing })
  val split = FindBooksViewState.Action.Split
  val join = FindBooksViewState.Action.Join
  VoiceTheme {
    FindBooks(
      viewState =
        FindBooksViewState(
          folderName = "Audiobooks",
          loading = false,
          bookCount = 164,
          focusedRow = null,
          rows =
            listOf(
              entry("Dune", 0, FindBooksViewState.Content.Book(5), split),
              entry("Hobbit", 0, FindBooksViewState.Content.File),
              entry("Die drei ???", 0, FindBooksViewState.Content.Books(160, series = true), join),
              entry("Folge 001", 1, FindBooksViewState.Content.File),
              entry("Folge 002", 1, FindBooksViewState.Content.File),
              FindBooksViewState.More(Uri.EMPTY, 158, 1),
              entry("Fantasy", 0, FindBooksViewState.Content.Books(3, series = false), join),
              entry("Sanderson", 1, FindBooksViewState.Content.Books(3, series = false), join),
              entry("Elantris", 2, FindBooksViewState.Content.Book(3), split),
              entry("Mistborn", 2, FindBooksViewState.Content.Books(2, series = true), join),
              entry("1 The Final Empire", 3, FindBooksViewState.Content.File),
              entry("2 The Well of Ascension", 3, FindBooksViewState.Content.File),
              entry("Rowling", 0, FindBooksViewState.Content.Books(2, series = false), join),
              entry("Harry Potter", 1, FindBooksViewState.Content.Books(2, series = true), join),
              entry("1 Philosopher's Stone", 2, FindBooksViewState.Content.Book(4), split),
            ),
          fixing = fixing,
          buttons = buttons,
          joinAll = fixing,
          sheet = null,
          confirmSave = false,
          editing = false,
          onboarding = true,
        ),
      onRowClick = {},
      onBooksVisible = {},
      onSplit = {},
      onJoin = {},
      onJoinAll = {},
      onShowMore = {},
      onAddClick = {},
      onFixClick = {},
      onDoneClick = {},
      onBackClick = {},
    )
  }
}
