@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.bookOverview.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.util.Calendar
import kotlin.time.Duration
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.strings.R
import voice.core.ui.CenteredContent
import voice.core.ui.HoldSplashScreenWhile
import voice.core.ui.MaxContentWidth
import voice.core.ui.R as UiR
import voice.core.ui.entrance
import voice.core.ui.rememberEntranceState
import voice.core.ui.segmentedShape
import voice.features.bookOverview.overview.AuthorEntryViewState
import voice.features.bookOverview.overview.BookOverviewLayoutMode
import voice.features.bookOverview.overview.BookOverviewViewState
import voice.features.bookOverview.overview.LibraryItem
import voice.features.bookOverview.stats.listenedText

@Composable
internal fun Library(
  viewState: BookOverviewViewState,
  gridState: LazyGridState,
  onBookClick: (BookId) -> Unit,
  onBookLongClick: (BookId) -> Unit,
  onSeriesClick: (String) -> Unit,
  onSeriesLongClick: (String) -> Unit,
  onAuthorClick: (String?) -> Unit,
  onAuthorLongClick: (AuthorEntryViewState) -> Unit,
  onPlayClick: (BookId) -> Unit,
  onSignInToSync: () -> Unit,
  onPermissionBugCardClick: () -> Unit,
  onListeningClick: () -> Unit,
  onSurveyClick: () -> Unit,
  onSurveyDismiss: () -> Unit,
  onSupportCardClick: () -> Unit,
  onSupportCardDismiss: () -> Unit,
  onShowFoldersClick: () -> Unit,
  onChooseFolderClick: () -> Unit,
  onAudioSeriesClick: () -> Unit,
  onFindFreeBooksClick: () -> Unit,
  onHiddenBooksClick: () -> Unit,
  onSelectionToggle: (List<BookId>) -> Unit,
  modifier: Modifier = Modifier,
) {
  var entered by rememberSaveable { mutableStateOf(false) }
  // ux: an author can be in two sections, and only the tapped tile flies
  var openedAuthor by rememberSaveable { mutableStateOf<String?>(null) }
  // guard: by identity, as a loaded empty library can equal the loading state
  val loading = viewState === BookOverviewViewState.Loading
  HoldSplashScreenWhile(loading = loading)
  if (loading) return
  val entrance = rememberEntranceState(animate = !entered)
  LaunchedEffect(Unit) { entered = true }
  val grid = viewState.layoutMode == BookOverviewLayoutMode.Grid
  val hero = viewState.hero
  val selection = viewState.selection
  val selected: (List<BookId>) -> Boolean? = { ids -> selection?.ids?.containsAll(ids) }
  val onItemClick: (List<BookId>, open: () -> Unit) -> Unit = { ids, open ->
    if (selection != null) onSelectionToggle(ids) else open()
  }

  CenteredContent(modifier = modifier) { centeredPadding ->
    val horizontalPadding = if (grid) 16.dp else centeredPadding
    // ux: sections further down join the stagger at the same time, so they don't lag behind when
    // scrolled to
    var nextEntranceIndex = 0
    fun entranceIndex() = nextEntranceIndex++.coerceAtMost(MAX_ENTRANCE_INDEX)
    // ux: in the grid, a card across a wide grid would leave a lot of empty space next to its
    // content
    val cardWidth = Modifier.wrapContentWidth(Alignment.Start).widthIn(max = MaxContentWidth)
    LazyVerticalGrid(
      state = gridState,
      columns = if (grid) BookGridCells else GridCells.Fixed(1),
      contentPadding =
        PaddingValues(
          start = horizontalPadding,
          end = horizontalPadding,
          top = 8.dp,
          // ux: room to scroll the last books above the floating play button or toolbar
          bottom = if (viewState.playButtonState != null || selection != null) 104.dp else 24.dp,
        ),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (viewState.showStoragePermissionBugCard) {
        val index = entranceIndex()
        item(span = { GridItemSpan(maxLineSpan) }) {
          PermissionBugCard(onPermissionBugCardClick, cardWidth.entrance(entrance, index))
        }
      }
      val greetingIndex = entranceIndex()
      item(key = "greeting", span = { GridItemSpan(maxLineSpan) }, contentType = "greeting") {
        Column {
          if (viewState.showSignInToSync) {
            SignInToSync(onSignInToSync, cardWidth)
          }
          LibraryGreeting(
            inProgressCount = viewState.inProgressCount,
            listenedThisWeek = viewState.listenedThisWeek,
            onListeningClick = onListeningClick,
            onAudioSeriesClick =
              onAudioSeriesClick.takeIf { viewState.showAudioSeries && selection == null },
            modifier =
              Modifier.entrance(entrance, greetingIndex)
                .padding(top = 16.dp, bottom = 20.dp, start = 4.dp),
          )
        }
      }
      if (viewState.showEmptyLibrary) {
        val index = entranceIndex()
        item(span = { GridItemSpan(maxLineSpan) }) {
          if (viewState.showFreeBooksStart) {
            EmptyLibraryStart(
              onFindFreeBooksClick = onFindFreeBooksClick,
              onChooseFolderClick = onChooseFolderClick,
              modifier = Modifier.entrance(entrance, index),
            )
          } else {
            EmptyLibrary(onShowFoldersClick, Modifier.entrance(entrance, index))
          }
        }
      }
      if (hero != null) {
        val index = entranceIndex()
        item(key = HERO_KEY, span = { GridItemSpan(maxLineSpan) }, contentType = "hero") {
          ContinueListeningCard(
            book = hero.value,
            upNext = viewState.upNext,
            playing = viewState.playButtonState == BookOverviewViewState.PlayButtonState.Playing,
            onClick = { onItemClick(listOf(hero.value.id)) { onBookClick(hero.value.id) } },
            onLongClick = { onBookLongClick(hero.value.id) },
            onPlayClick = { onPlayClick(hero.value.id) },
            selected = selected(listOf(hero.value.id)),
            modifier = cardWidth.entrance(entrance, index),
          )
        }
      }
      if (viewState.showSurveyCard) {
        val index = entranceIndex()
        item(key = "survey", span = { GridItemSpan(maxLineSpan) }, contentType = "survey") {
          SurveyCard(
            onClick = onSurveyClick,
            onDismiss = onSurveyDismiss,
            modifier =
              cardWidth.entrance(entrance, index).padding(top = if (hero != null) 16.dp else 0.dp),
          )
        }
      }
      val supportCardHours = viewState.supportCardHours
      if (supportCardHours != null) {
        val index = entranceIndex()
        item(key = "support", span = { GridItemSpan(maxLineSpan) }, contentType = "support") {
          SupportCard(
            hoursListened = supportCardHours,
            onClick = onSupportCardClick,
            onDismiss = onSupportCardDismiss,
            modifier =
              cardWidth.entrance(entrance, index).padding(top = if (hero != null) 16.dp else 0.dp),
          )
        }
      }
      BookCategory.entries.forEach { category ->
        val items = viewState.sections[category].orEmpty()
        if (items.isEmpty()) return@forEach
        val finished = category == BookCategory.FINISHED
        val headerIndex = entranceIndex()
        item(key = category, span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
          Header(
            category = category,
            count = items.size,
            modifier =
              Modifier.entrance(entrance, headerIndex)
                .padding(top = 32.dp, bottom = 12.dp, start = 4.dp),
          )
        }
        val itemIndexes = items.map { entranceIndex() }
        if (grid) {
          itemsIndexed(
            items = items,
            key = { _, item -> item.key },
            contentType = { _, item ->
              when (item) {
                is LibraryItem.Book -> "gridBook"
                is LibraryItem.Series -> "gridSeries"
                is LibraryItem.Author -> "gridAuthor"
              }
            },
          ) { index, item ->
            val itemModifier =
              Modifier.entrance(entrance, itemIndexes[index]).padding(bottom = 8.dp)
            when (item) {
              is LibraryItem.Book ->
                GridBook(
                  book = item.state.value,
                  onBookClick = { id -> onItemClick(listOf(id)) { onBookClick(id) } },
                  onBookLongClick = onBookLongClick,
                  finished = finished,
                  selected = selected(listOf(item.id)),
                  modifier = itemModifier,
                )
              is LibraryItem.Series ->
                GridSeries(
                  series = item.series,
                  onClick = {
                    onItemClick(item.series.bookIds) { onSeriesClick(item.series.name) }
                  },
                  onLongClick = { onSeriesLongClick(item.series.name) },
                  selected = selected(item.series.bookIds),
                  modifier = itemModifier,
                )
              is LibraryItem.Author ->
                GridAuthor(
                  author = item.author,
                  onClick = {
                    onItemClick(item.author.bookIds) {
                      openedAuthor = item.key
                      onAuthorClick(item.author.name)
                    }
                  },
                  flies = item.key == openedAuthor,
                  selected = selected(item.author.bookIds),
                  onLongClick = { onAuthorLongClick(item.author) },
                  modifier = itemModifier,
                )
            }
          }
        } else {
          itemsIndexed(
            items = items,
            key = { _, item -> item.key },
            contentType = { _, item ->
              when (item) {
                is LibraryItem.Book -> "listBook"
                is LibraryItem.Series -> "listSeries"
                is LibraryItem.Author -> "listAuthor"
              }
            },
          ) { index, item ->
            val shape = segmentedShape(index, items.size)
            val itemModifier =
              Modifier.entrance(entrance, itemIndexes[index]).padding(bottom = 2.dp)
            when (item) {
              is LibraryItem.Book ->
                ListBookRow(
                  book = item.state.value,
                  onBookClick = { id -> onItemClick(listOf(id)) { onBookClick(id) } },
                  onBookLongClick = onBookLongClick,
                  finished = finished,
                  shape = shape,
                  selected = selected(listOf(item.id)),
                  modifier = itemModifier,
                )
              is LibraryItem.Series ->
                ListSeriesRow(
                  series = item.series,
                  onClick = {
                    onItemClick(item.series.bookIds) { onSeriesClick(item.series.name) }
                  },
                  onLongClick = { onSeriesLongClick(item.series.name) },
                  shape = shape,
                  selected = selected(item.series.bookIds),
                  modifier = itemModifier,
                )
              is LibraryItem.Author ->
                ListAuthorRow(
                  author = item.author,
                  onClick = {
                    onItemClick(item.author.bookIds) {
                      openedAuthor = item.key
                      onAuthorClick(item.author.name)
                    }
                  },
                  flies = item.key == openedAuthor,
                  shape = shape,
                  selected = selected(item.author.bookIds),
                  onLongClick = { onAuthorLongClick(item.author) },
                  modifier = itemModifier,
                )
            }
          }
        }
      }
      // product: where the books were, so they can still be found weeks later
      if (viewState.hiddenBookCount > 0 && !viewState.showHiddenBooks) {
        val index = entranceIndex()
        item(
          key = "hiddenBooks",
          span = { GridItemSpan(maxLineSpan) },
          contentType = "hiddenBooks",
        ) {
          HiddenBooksButton(
            count = viewState.hiddenBookCount,
            onClick = onHiddenBooksClick,
            modifier =
              Modifier.entrance(entrance, index)
                .padding(top = 24.dp)
                .wrapContentWidth(Alignment.CenterHorizontally),
          )
        }
      }
      if (viewState.showFindMoreFreeBooks) {
        val index = entranceIndex()
        item(
          key = "findMoreFreeBooks",
          span = { GridItemSpan(maxLineSpan) },
          contentType = "findMoreFreeBooks",
        ) {
          FindMoreFreeBooksButton(
            onClick = onFindFreeBooksClick,
            modifier =
              Modifier.entrance(entrance, index)
                .padding(top = 24.dp)
                .wrapContentWidth(Alignment.CenterHorizontally),
          )
        }
      }
      item(span = { GridItemSpan(maxLineSpan) }, contentType = "navigationBarSpacer") {
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
      }
    }
  }
}

private const val MAX_ENTRANCE_INDEX = 6

internal const val HERO_KEY = "hero"

@Composable
internal fun LibraryGreeting(
  inProgressCount: Int,
  listenedThisWeek: Duration?,
  onListeningClick: () -> Unit,
  onAudioSeriesClick: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  val greeting = remember {
    when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
      in 5..11 -> R.string.library_greeting_morning
      in 12..16 -> R.string.library_greeting_afternoon
      in 17..21 -> R.string.library_greeting_evening
      else -> R.string.library_greeting_night
    }
  }
  Column(modifier = modifier) {
    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      itemVerticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = stringResource(greeting),
        style = MaterialTheme.typography.displaySmallEmphasized,
        modifier = Modifier.padding(end = if (onAudioSeriesClick == null) 0.dp else 8.dp),
      )
      if (onAudioSeriesClick != null) {
        FilledTonalButton(
          onClick = onAudioSeriesClick,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
          shapes = ButtonDefaults.shapes(),
        ) {
          Icon(
            painterResource(UiR.drawable.ic_headphones),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.audio_series_title))
        }
      }
    }
    val inProgress =
      if (inProgressCount > 0) {
        pluralStringResource(R.plurals.library_header_in_progress, inProgressCount, inProgressCount)
      } else {
        null
      }
    if (listenedThisWeek == null) {
      if (inProgress != null) {
        // ux: the same height as the row below, so the books don't jump when the time loads
        Text(
          text = inProgress,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(),
        )
      }
      return@Column
    }
    val week =
      listenedThisWeek
        .takeIf { it.inWholeMinutes > 0 || inProgress == null }
        ?.let { stringResource(R.string.library_header_listened_this_week, listenedText(it)) }
    val emphasis =
      SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    Row(
      Modifier.heightIn(min = 48.dp)
        .clip(MaterialTheme.shapes.small)
        .clickable(role = Role.Button, onClick = onListeningClick),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text =
          buildAnnotatedString {
            if (inProgress != null) append(inProgress)
            if (inProgress != null && week != null) append(" · ")
            if (week != null) withStyle(emphasis) { append(week) }
          },
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1F, fill = false),
      )
      Icon(
        painterResource(UiR.drawable.ic_chevron_right),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

@Composable
private fun FindMoreFreeBooksButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  TextButton(onClick = onClick, modifier = modifier) {
    Icon(
      painter = painterResource(UiR.drawable.ic_search),
      contentDescription = null,
      modifier = Modifier.size(ButtonDefaults.IconSize),
    )
    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
    Text(stringResource(R.string.free_books_find_more))
  }
}

@Composable
private fun HiddenBooksButton(
  count: Int,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  TextButton(
    onClick = onClick,
    modifier = modifier,
    colors =
      ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
  ) {
    Icon(
      painter = painterResource(UiR.drawable.ic_visibility_off),
      contentDescription = null,
      modifier = Modifier.size(ButtonDefaults.IconSize),
    )
    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
    Text(pluralStringResource(R.plurals.library_hidden_books, count, count))
  }
}

@Composable
private fun SignInToSync(onClick: () -> Unit, modifier: Modifier = Modifier) {
  Surface(
    onClick = onClick,
    modifier = modifier,
    shape = MaterialTheme.shapes.largeIncreased,
    color = MaterialTheme.colorScheme.secondaryContainer,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(painterResource(UiR.drawable.ic_sync), contentDescription = null)
      Column(Modifier.weight(1f)) {
        Text(
          stringResource(R.string.audiobookshelf_sync_paused),
          style = MaterialTheme.typography.titleMedium,
        )
        Text(
          stringResource(R.string.audiobookshelf_sign_in_to_sync),
          style = MaterialTheme.typography.labelLarge,
        )
      }
      Icon(painterResource(UiR.drawable.ic_chevron_right), contentDescription = null)
    }
  }
}
