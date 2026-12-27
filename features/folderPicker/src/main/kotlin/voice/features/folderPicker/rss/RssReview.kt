@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package voice.features.folderPicker.rss

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid
import voice.core.data.BookId
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.RssCatalog
import voice.core.freebooks.RssChoice
import voice.core.freebooks.RssFeed
import voice.core.freebooks.RssStory
import voice.core.freebooks.stories
import voice.core.strings.R as StringsR
import voice.core.ui.OnboardingButton
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.core.ui.bookText
import voice.core.ui.segmentedShape
import voice.features.folderPicker.selectType.BookInitial
import voice.features.folderPicker.selectType.ReviewItemModifier
import voice.features.folderPicker.selectType.formatDuration

private sealed class Page {
  val key = Uuid.random().toString()

  class Search(val picking: Boolean) : Page() {
    var query by mutableStateOf("")
  }

  class Story(val books: List<RssStory>, val fromPicker: Boolean = false) : Page()

  class Destination : Page()

  class Edit(val target: BookId?) : Page()
}

@Composable
internal fun RssReview(
  catalog: RssCatalog,
  busy: Boolean,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  onOpenBook: (BookId) -> Unit,
  onSave: (RssChoice) -> Unit,
  appendTo: BookId?,
  onReplace: () -> Unit,
) {
  val feed = catalog.feed
  val stories = remember(catalog) { feed.stories(catalog.owners.keys) }
  val groups = remember(stories) { stories.groupBy { it.series ?: it }.values.toList() }
  var path by
    retain(catalog, appendTo) {
      val first =
        when {
          appendTo != null -> Page.Search(picking = true)
          groups.size == 1 -> Page.Story(groups.single())
          else -> Page.Search(picking = false)
        }
      mutableStateOf(listOf<Page>(first))
    }
  var selected by retain(catalog, appendTo) { mutableStateOf(emptyList<FreeBookChapter>()) }
  val states = key(catalog, appendTo) { rememberSaveableStateHolder() }
  fun back() {
    if (busy) return
    if (path.size == 1) return onBack()
    states.removeState(path.last().key)
    path = path.dropLast(1)
  }
  fun pick() {
    if (busy) return
    selected = emptyList()
    path = path + Page.Search(picking = true)
  }
  fun create() {
    val urls = selected.mapTo(mutableSetOf()) { it.url }
    val season = stories.find {
      it.season != null &&
        it.episodes.size == urls.size &&
        it.episodes.all { part -> part.url in urls }
    }
    path =
      path + if (season != null) Page.Story(listOf(season), fromPicker = true) else Page.Edit(null)
  }

  BackHandler(onBack = ::back)
  val source = path.size == 1 && appendTo == null && catalog.sourceId != null
  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          val title =
            when (val page = path.last()) {
              is Page.Search ->
                if (page.picking) stringResource(StringsR.string.rss_choose) else feed.title
              is Page.Destination -> stringResource(StringsR.string.rss_add_existing)
              is Page.Edit ->
                stringResource(
                  if (page.target == null) StringsR.string.rss_create
                  else StringsR.string.rss_add_chapters,
                )
              is Page.Story -> feed.title
            }
          Text(
            title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleLargeEmphasized,
          )
        },
        navigationIcon = {
          IconButton(onClick = ::back) {
            Icon(
              painterResource(UiR.drawable.ic_arrow_back),
              stringResource(StringsR.string.common_action_back),
            )
          }
        },
        actions = {
          if (busy) LoadingIndicator(Modifier.size(40.dp))
          else if (source) SourceActions(onRefresh, onReplace)
        },
      )
    },
  ) { padding ->
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
      val pinActions = maxHeight >= 440.dp * LocalDensity.current.fontScale
      val motion = MaterialTheme.motionScheme
      key(states) {
        AnimatedContent(
          targetState = path,
          transitionSpec = {
            val direction =
              if (targetState.size > initialState.size) SlideDirection.Start else SlideDirection.End
            val enter = slideIntoContainer(direction, motion.defaultSpatialSpec()) { it / 4 }
            val exit = slideOutOfContainer(direction, motion.defaultSpatialSpec()) { it / 4 }
            (enter + fadeIn(motion.defaultEffectsSpec())) togetherWith
              (exit + fadeOut(motion.fastEffectsSpec()))
          },
        ) { pages ->
          val page = pages.last()
          states.SaveableStateProvider(page.key) {
            when (page) {
              is Page.Story ->
                StoryPreview(
                  catalog,
                  page.books,
                  page.fromPicker,
                  pinActions,
                  busy,
                  ::pick,
                  onOpenBook,
                  onSave,
                )
              is Page.Search -> {
                if (page.picking) {
                  EpisodePicker(
                    catalog = catalog,
                    query = page.query,
                    onQuery = { page.query = it },
                    selected = selected,
                    onSelection = { selected = it },
                    appendTo = appendTo,
                    onCreate = {
                      if (appendTo != null) path = path + Page.Edit(appendTo) else create()
                    },
                    onAppend = { path = path + Page.Destination() },
                  )
                } else {
                  Stories(catalog, groups, page.query, { page.query = it }, ::pick) {
                    if (!busy) path = path + Page.Story(it)
                  }
                }
              }
              is Page.Destination -> BookPicker(catalog.books) { path = path + Page.Edit(it) }
              is Page.Edit ->
                EditBook(
                  episodes = selected,
                  defaultTitle =
                    page.target?.let { catalog.books.getValue(it) }
                      ?: selected.firstOrNull()?.name.orEmpty().ifBlank { feed.title },
                  appendTo = page.target,
                  busy = busy,
                  onReorder = { selected = it },
                  onSave = onSave,
                )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SourceActions(onRefresh: () -> Unit, onReplace: () -> Unit) {
  Row {
    IconButton(onClick = onRefresh) {
      Icon(painterResource(UiR.drawable.ic_sync), stringResource(StringsR.string.rss_refresh))
    }
    var menu by remember { mutableStateOf(false) }
    Box {
      IconButton(onClick = { menu = true }) {
        Icon(
          painterResource(UiR.drawable.ic_more_vert),
          stringResource(StringsR.string.common_action_more),
        )
      }
      DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        DropdownMenuItem(
          text = { Text(stringResource(StringsR.string.rss_replace_link)) },
          onClick = {
            menu = false
            onReplace()
          },
        )
      }
    }
  }
}

@Composable
internal fun ReviewList(
  pinActions: Boolean = true,
  actions: @Composable () -> Unit = {},
  content: LazyListScope.() -> Unit,
) {
  val buttons =
    @Composable {
      Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        actions()
      }
    }
  Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
    LazyColumn(
      modifier = ReviewItemModifier.weight(1F).imePadding(),
      contentPadding = PaddingValues(vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      content()
      if (!pinActions) item { buttons() }
    }
    if (pinActions) Box(ReviewItemModifier) { buttons() }
  }
}

@Composable
private fun Stories(
  catalog: RssCatalog,
  groups: List<List<RssStory>>,
  query: String,
  onQuery: (String) -> Unit,
  onPick: () -> Unit,
  onStory: (List<RssStory>) -> Unit,
) {
  val matches =
    remember(groups, query) {
      val term = query.trim()
      groups.filter { books ->
        books.any { book ->
          book.title.contains(term, true) ||
            book.series?.contains(term, true) == true ||
            book.episodes.any { it.name.contains(term, true) }
        }
      }
    }
  ReviewList(
    actions = {
      OnboardingButton(stringResource(StringsR.string.rss_choose), onPick, primary = false)
    },
  ) {
    item { FeedHeader(catalog.feed) }
    item { FeedSearch(query, onQuery, matches.isEmpty()) }
    itemsIndexed(matches) { index, books ->
      val title = books.first().series ?: books.first().title
      val episodes = remember(books) { books.flatMap { it.episodes } }
      Surface(
        onClick = { onStory(books) },
        shape = segmentedShape(index, matches.size),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          if (LocalDensity.current.fontScale < 1.5F) BookInitial(title, index, vivid = true)
          Column(Modifier.weight(1F)) {
            Text(title, style = MaterialTheme.typography.titleMediumEmphasized.bookText())
            val seasons =
              if (books.first().series != null)
                pluralStringResource(StringsR.plurals.rss_seasons, books.size, books.size)
              else null
            val details = episodes.singleOrNull()?.details()?.ifBlank { null } ?: summary(episodes)
            Detail(listOfNotNull(seasons, details).joinToString(" · "))
            if (episodes.all { it.url in catalog.owners })
              Detail(stringResource(StringsR.string.free_books_in_library))
          }
          Icon(painterResource(UiR.drawable.ic_chevron_right), null)
        }
      }
    }
  }
}

@Composable
internal fun FeedSearch(query: String, onQuery: (String) -> Unit, empty: Boolean) {
  OutlinedTextField(
    value = query,
    onValueChange = onQuery,
    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
    leadingIcon = { Icon(painterResource(UiR.drawable.ic_search), null) },
    placeholder = { Text(stringResource(StringsR.string.rss_search)) },
    trailingIcon = {
      if (query.isNotEmpty()) {
        IconButton(onClick = { onQuery("") }) {
          Icon(
            painterResource(UiR.drawable.ic_close),
            stringResource(StringsR.string.library_search_clear),
          )
        }
      }
    },
    shape = CircleShape,
    singleLine = true,
  )
  if (empty) Detail(stringResource(StringsR.string.rss_no_results))
}

@Composable
internal fun FeedHeader(feed: RssFeed, chapters: Boolean = false) {
  Row(
    modifier = Modifier.padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    if (!feed.coverUrl.isNullOrBlank()) {
      AsyncImage(
        model = "rss+${feed.coverUrl}",
        contentDescription = null,
        modifier = Modifier.size(72.dp).clip(RoundedCornerShape(percent = 12)),
      )
    }
    Column {
      feed.author?.let { Text(it, style = MaterialTheme.typography.bodyLarge.bookText()) }
      Detail(summary(feed.episodes, chapters))
    }
  }
}

@Composable
internal fun summary(episodes: List<FreeBookChapter>, chapters: Boolean = false): String {
  val quantity =
    if (chapters) StringsR.plurals.folder_review_chapter_count
    else StringsR.plurals.free_books_series_episodes
  val duration =
    remember(episodes) {
      if (episodes.any { it.duration <= Duration.ZERO }) null
      else episodes.fold(Duration.ZERO) { sum, chapter -> sum + chapter.duration }
    }
  return listOfNotNull(
      pluralStringResource(quantity, episodes.size, episodes.size),
      duration?.let { formatDuration(it) },
    )
    .joinToString(" · ")
}

@Composable
internal fun Detail(text: String) {
  Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@Composable
@PreviewLightDark
@Preview(fontScale = 2F, name = "large text")
@Preview(device = "spec:width=891dp,height=411dp", name = "landscape")
private fun RssReviewPreview() {
  val books =
    listOf("Der nasse Fisch", "Der stumme Tod", "Goldstein").mapIndexed { index, name ->
      FreeBookChapter("episode$index", "$name (1/1)", 70.minutes, 0, season = index + 1)
    }
  VoiceTheme {
    RssReview(
      RssCatalog(RssFeed("", "Babylon Berlin", "WDR", null, books, serial = false)),
      false,
      {},
      {},
      {},
      {},
      appendTo = null,
      onReplace = {},
    )
  }
}
