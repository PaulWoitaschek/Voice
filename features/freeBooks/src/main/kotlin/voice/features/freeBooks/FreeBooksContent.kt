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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import coil3.compose.AsyncImage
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
  tab: FreeBooksTab,
  onBookClick: (String) -> Unit,
  onRetry: () -> Unit,
  onLoadMore: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val bottomInset =
    WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
  AnimatedContent(
    targetState = content,
    modifier = modifier.fillMaxSize(),
    contentKey = { it::class },
    transitionSpec = { fadeIn() togetherWith fadeOut() },
  ) { state ->
    when (state) {
      FreeBooksContent.Loading ->
        Box(
          modifier = Modifier.fillMaxSize().padding(bottom = bottomInset),
          contentAlignment = Alignment.Center,
        ) {
          LoadingIndicator(Modifier.size(64.dp))
        }
      FreeBooksContent.Error ->
        Message(
          icon = UiR.drawable.ic_cloud_off,
          shape = MaterialShapes.SoftBurst,
          containerColor = MaterialTheme.colorScheme.errorContainer,
          contentColor = MaterialTheme.colorScheme.onErrorContainer,
          text = stringResource(StringsR.string.free_books_error_message),
          modifier = Modifier.padding(bottom = bottomInset),
        ) {
          RetryButton(onRetry)
        }
      is FreeBooksContent.Empty ->
        Message(
          icon = UiR.drawable.ic_search_off,
          shape = MaterialShapes.Flower,
          containerColor = MaterialTheme.colorScheme.tertiaryContainer,
          contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
          text =
            stringResource(
              when (tab) {
                FreeBooksTab.Series -> StringsR.string.free_books_series_search_empty
                FreeBooksTab.Audiobooks -> StringsR.string.free_books_search_empty
              },
              state.search.ifEmpty { state.genre?.displayName().orEmpty() },
            ),
          modifier = Modifier.padding(bottom = bottomInset),
        )
      is FreeBooksContent.Books ->
        BookGrid(
          state = state,
          contentPadding =
            PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp + bottomInset),
          onBookClick = onBookClick,
          onLoadMore = onLoadMore,
        )
    }
  }
}

@Composable
private fun BookGrid(
  state: FreeBooksContent.Books,
  contentPadding: PaddingValues,
  onBookClick: (String) -> Unit,
  onLoadMore: () -> Unit,
) {
  LazyVerticalGrid(
    columns = GridCells.Adaptive(minSize = 128.dp),
    modifier = Modifier.fillMaxSize(),
    contentPadding = contentPadding,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    items(items = state.books, key = { it.identifier }, contentType = { "book" }) { book ->
      FreeBookTile(book = book, onClick = { onBookClick(book.identifier) })
    }
    if (state.more != FreeBooksContent.More.None) {
      item(key = "more", span = { GridItemSpan(maxLineSpan) }, contentType = "more") {
        val currentOnLoadMore by rememberUpdatedState(onLoadMore)
        // ux: the next books load when the listener reaches the end, and again after each page
        LaunchedEffect(state.books.size, state.more) {
          if (state.more == FreeBooksContent.More.Available) currentOnLoadMore()
        }
        Box(
          modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
          contentAlignment = Alignment.Center,
        ) {
          if (state.more == FreeBooksContent.More.Failed) {
            RetryButton(onLoadMore)
          } else {
            LoadingIndicator()
          }
        }
      }
    }
  }
}

@Composable
private fun FreeBookTile(
  book: FreeBookViewState,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val inLibrary = stringResource(StringsR.string.free_books_in_library)
  Column(
    modifier =
      modifier
        .clip(MaterialTheme.shapes.largeIncreased)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) {
          if (book.inLibrary) stateDescription = inLibrary
        }
        .padding(4.dp),
  ) {
    Box {
      FreeBookCover(cover = book.cover, modifier = Modifier.fillMaxWidth().aspectRatio(1F))
      CheckBadge(
        visible = book.inLibrary,
        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
        outlineColor = MaterialTheme.colorScheme.surface,
      )
    }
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
    modifier =
      modifier
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 32.dp, vertical = 32.dp),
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
