@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.freeBooks

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import coil3.compose.AsyncImage
import voice.core.freebooks.RssSource
import voice.core.freebooks.SeriesSection
import voice.core.strings.R as StringsR
import voice.core.ui.CheckBadge
import voice.core.ui.R as UiR
import voice.core.ui.ShapedIcon
import voice.core.ui.bookText

// mirror: the covers in the library, [voice.features.bookOverview.views.CoverShape]
internal val FreeBookCoverShape = RoundedCornerShape(percent = 12)

@Composable
internal fun FreeBooksContent(
  content: FreeBooksContent,
  bottomBarHeight: Dp,
  sources: List<RssSource>?,
  onFeedClick: (String?) -> Unit,
  catalogHeader: @Composable () -> Unit,
  onBookClick: (String) -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val bottomInset =
    maxOf(
      bottomBarHeight,
      WindowInsets.navigationBars
        .union(WindowInsets.ime)
        .asPaddingValues()
        .calculateBottomPadding(),
    )
  val padding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp + bottomInset)
  var section by rememberSaveable { mutableStateOf(SeriesSection.Tonight) }
  fun LazyGridScope.recommendations(catalog: FreeBooksContent.Books) {
    val picks = catalog.picks
    if (picks.isEmpty()) return
    item(span = { GridItemSpan(maxLineSpan) }, key = "recommendations") {
      SeriesRecommendations(
        picks = picks,
        section = section,
        onSelect = { section = it },
        onBookClick = onBookClick,
      )
    }
    item(span = { GridItemSpan(maxLineSpan) }, key = "all") {
      Text(
        stringResource(StringsR.string.free_books_discovery_all),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() },
      )
    }
  }
  if (sources != null) {
    BookGrid(
      books = (content as? FreeBooksContent.Books)?.books.orEmpty(),
      contentPadding = padding,
      onBookClick = onBookClick,
      modifier = modifier,
    ) {
      savedSources(sources, onFeedClick)
      item(span = { GridItemSpan(maxLineSpan) }, key = "catalog") { catalogHeader() }
      if (content is FreeBooksContent.Books) {
        recommendations(content)
      } else {
        item(span = { GridItemSpan(maxLineSpan) }) { CatalogStatus(content, onRetry) }
      }
    }
    return
  }
  AnimatedContent(
    targetState = content,
    modifier = modifier.fillMaxSize(),
    contentKey = { it::class },
    transitionSpec = { fadeIn() togetherWith fadeOut() },
  ) { state ->
    if (state is FreeBooksContent.Books) {
      key(state.picks.isNotEmpty()) {
        BookGrid(books = state.books, contentPadding = padding, onBookClick = onBookClick) {
          recommendations(state)
        }
      }
    } else {
      CatalogStatus(
        state,
        onRetry,
        Modifier.padding(bottom = bottomInset).fillMaxSize().verticalScroll(rememberScrollState()),
      )
    }
  }
}

private fun LazyGridScope.savedSources(sources: List<RssSource>, onFeedClick: (String?) -> Unit) {
  if (sources.isNotEmpty()) {
    item(span = { GridItemSpan(maxLineSpan) }, key = "sources") {
      Text(
        stringResource(StringsR.string.audio_series_sources),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() },
      )
    }
    items(sources, key = { "feed/${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { source ->
      ListItem(
        supportingContent = {
          val count =
            pluralStringResource(
              StringsR.plurals.library_search_browse_book_count,
              source.bookCount,
              source.bookCount,
            )
          Text(listOfNotNull(source.author, count).joinToString(" · "))
        },
        leadingContent = {
          Icon(painterResource(UiR.drawable.ic_rss_feed), contentDescription = null)
        },
        trailingContent = {
          Icon(painterResource(UiR.drawable.ic_chevron_right), contentDescription = null)
        },
        colors =
          ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier =
          Modifier.clip(MaterialTheme.shapes.large).clickable(role = Role.Button) {
            onFeedClick(source.id)
          },
      ) {
        Text(source.title, style = MaterialTheme.typography.titleMedium)
      }
    }
  }
  item(span = { GridItemSpan(maxLineSpan) }, key = "addFeed") {
    ListItem(
      leadingContent = {
        Icon(painterResource(UiR.drawable.ic_rss_feed), contentDescription = null)
      },
      trailingContent = {
        Icon(painterResource(UiR.drawable.ic_add), contentDescription = null)
      },
      colors =
        ListItemDefaults.colors(
          containerColor = MaterialTheme.colorScheme.primaryContainer,
          headlineColor = MaterialTheme.colorScheme.onPrimaryContainer,
          leadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
          trailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
      modifier =
        Modifier.clip(MaterialTheme.shapes.large).clickable(role = Role.Button) {
          onFeedClick(null)
        },
    ) {
      Text(stringResource(StringsR.string.rss_add), style = MaterialTheme.typography.titleMedium)
    }
  }
}

@Composable
private fun CatalogStatus(
  state: FreeBooksContent,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  when (state) {
    FreeBooksContent.Loading ->
      Box(
        modifier = modifier.fillMaxWidth().padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
      ) {
        LoadingIndicator(Modifier.size(64.dp))
      }
    FreeBooksContent.Error ->
      Message(
        icon = UiR.drawable.ic_error,
        shape = MaterialShapes.SoftBurst,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        text = stringResource(StringsR.string.common_error_generic_message),
        modifier = modifier,
      ) {
        RetryButton(onRetry)
      }
    is FreeBooksContent.Empty ->
      Message(
        icon = UiR.drawable.ic_search_off,
        shape = MaterialShapes.Flower,
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        text = stringResource(StringsR.string.free_books_series_search_empty, state.search),
        modifier = modifier,
      )
    is FreeBooksContent.Books -> Unit
  }
}

@Composable
private fun BookGrid(
  books: List<FreeBookViewState>,
  contentPadding: PaddingValues,
  onBookClick: (String) -> Unit,
  modifier: Modifier = Modifier,
  header: LazyGridScope.() -> Unit = {},
) {
  LazyVerticalGrid(
    columns = GridCells.Adaptive(minSize = 128.dp),
    modifier = modifier.fillMaxSize(),
    contentPadding = contentPadding,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    header()
    items(items = books, key = { "book/${it.identifier}" }) { book ->
      FreeBookTile(book = book, onClick = { onBookClick(book.identifier) })
    }
  }
}

@Composable
private fun FreeBookTile(
  book: FreeBookViewState,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier =
      modifier.clip(MaterialTheme.shapes.largeIncreased).bookButton(book, onClick).padding(4.dp),
  ) {
    CatalogCover(book)
    Spacer(Modifier.height(8.dp))
    Text(
      text = book.title,
      style = MaterialTheme.typography.titleSmallEmphasized.bookText(),
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
    if (book.author != null) {
      Text(
        text = book.author,
        style = MaterialTheme.typography.labelMedium.bookText(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
@ReadOnlyComposable
internal fun Modifier.bookButton(book: FreeBookViewState, onClick: () -> Unit): Modifier {
  val inLibrary = stringResource(StringsR.string.free_books_in_library)
  return clickable(role = Role.Button, onClick = onClick).semantics {
    if (book.inLibrary) stateDescription = inLibrary
  }
}

@Composable
internal fun CatalogCover(book: FreeBookViewState, modifier: Modifier = Modifier) {
  Box(modifier.aspectRatio(1F)) {
    FreeBookCover(cover = book.cover, modifier = Modifier.matchParentSize())
    CheckBadge(
      visible = book.inLibrary,
      modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
      outlineColor = MaterialTheme.colorScheme.surface,
    )
  }
}

@Composable
internal fun FreeBookCover(
  cover: String,
  modifier: Modifier = Modifier,
) {
  val placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest)
  AsyncImage(
    model = cover,
    contentDescription = null,
    contentScale = ContentScale.Crop,
    placeholder = placeholder,
    error = placeholder,
    fallback = placeholder,
    modifier =
      modifier
        .clip(FreeBookCoverShape)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
  )
}

@Composable
private fun Message(
  @DrawableRes icon: Int,
  shape: RoundedPolygon,
  containerColor: Color,
  contentColor: Color,
  text: String,
  modifier: Modifier = Modifier,
  action: (@Composable () -> Unit)? = null,
) {
  Column(
    modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    ShapedIcon(
      icon = icon,
      shape = shape,
      containerColor = containerColor,
      contentColor = contentColor,
      size = 112.dp,
    )
    Text(
      text = text,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
    )
    if (action != null) {
      action()
    }
  }
}

@Composable
internal fun RetryButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  FilledTonalButton(onClick = onClick, shapes = ButtonDefaults.shapes(), modifier = modifier) {
    Icon(
      painter = painterResource(UiR.drawable.ic_replay),
      contentDescription = null,
      modifier = Modifier.size(ButtonDefaults.IconSize),
    )
    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
    Text(stringResource(StringsR.string.free_books_error_retry))
  }
}
